#define _GNU_SOURCE
#include <android/dlext.h>
#include <android/log.h>
#include <ctype.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <vulkan/vulkan.h>

#define TAG "KLEE-ProxyHAL"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/* ---- Exact AOSP hardware.h + hwvulkan.h 64-bit ABI ---- */

#define HARDWARE_MODULE_TAG 0x48574D54U /* 'H','W','M','T' */
#define HARDWARE_DEVICE_TAG 0x48574454U /* 'H','W','D','T' */
#define HARDWARE_HAL_API_VERSION 0x0100U
#define HWVULKAN_HARDWARE_MODULE_ID "vulkan"
#define HWVULKAN_MODULE_API_VERSION_0_1 0x0001U
#define HWVULKAN_DEVICE_API_VERSION_0_1 0x00010000U
#define HWVULKAN_DEVICE_0 "vk0"

struct hw_module_t;
struct hw_device_t;

typedef struct hw_module_methods_t {
    int (*open)(const struct hw_module_t *module, const char *id, struct hw_device_t **device);
} hw_module_methods_t;

typedef struct hw_module_t {
    uint32_t tag;
    uint16_t module_api_version;
    uint16_t hal_api_version;
    const char *id;
    const char *name;
    const char *author;
    struct hw_module_methods_t *methods;
    void *dso;
#ifdef __LP64__
    uint64_t reserved[32 - 7];
#else
    uint32_t reserved[32 - 7];
#endif
} hw_module_t;

typedef struct hw_device_t {
    uint32_t tag;
    uint32_t version;
    struct hw_module_t *module;
#ifdef __LP64__
    uint64_t reserved[12];
#else
    uint32_t reserved[12];
#endif
    int (*close)(struct hw_device_t *device);
} hw_device_t;

typedef struct hwvulkan_module_t {
    struct hw_module_t common;
} hwvulkan_module_t;

typedef struct hwvulkan_device_t {
    struct hw_device_t common;
    PFN_vkEnumerateInstanceExtensionProperties EnumerateInstanceExtensionProperties;
    PFN_vkCreateInstance CreateInstance;
    PFN_vkGetInstanceProcAddr GetInstanceProcAddr;
} hwvulkan_device_t;

/* Optional Android linker namespace helpers resolved dynamically (zero link-time dep) */
struct android_namespace_t;
typedef struct android_namespace_t *(*pfn_android_get_exported_namespace)(const char *name);
typedef struct android_namespace_t *(*pfn_android_create_namespace)(
    const char *name,
    const char *ld_library_path,
    const char *default_library_path,
    uint64_t type,
    const char *permitted_when_isolated_path,
    struct android_namespace_t *parent
);

#ifndef ANDROID_NAMESPACE_TYPE_SHARED
#define ANDROID_NAMESPACE_TYPE_SHARED 0x2ULL
#endif

/* Re-entrancy and wrapper-driver protection:
 * If a custom wrapper driver (e.g. libvulkan_mali_wrapper.so) opens /vendor/lib64/hw/vulkan.*.so
 * trying to access the real stock Mali HAL underneath, we detect that custom is already active
 * in this process (or currently opening on this thread) and transparently route to STOCK. */
static __thread int t_in_open = 0;
static atomic_int s_custom_active = 0;

/* Forward declaration of HMI so dladdr(&HMI, ...) can locate our mount directory */
extern hwvulkan_module_t HMI;

static void get_self_dir(char *out_dir, size_t out_size) {
    Dl_info info;
    memset(&info, 0, sizeof(info));
    if (dladdr((void *)&HMI, &info) != 0 && info.dli_fname && info.dli_fname[0] == '/') {
        const char *slash = strrchr(info.dli_fname, '/');
        if (slash && slash > info.dli_fname) {
            size_t len = (size_t)(slash - info.dli_fname);
            if (len < out_size) {
                memcpy(out_dir, info.dli_fname, len);
                out_dir[len] = '\0';
                return;
            }
        }
    }
    snprintf(out_dir, out_size, "/vendor/lib64/hw");
}

static void read_proc_name(char *proc_out, size_t proc_size, char *pkg_out, size_t pkg_size) {
    proc_out[0] = '\0';
    pkg_out[0] = '\0';
    int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    ssize_t n = read(fd, proc_out, proc_size - 1);
    close(fd);
    if (n <= 0) {
        proc_out[0] = '\0';
        return;
    }
    proc_out[n] = '\0';
    /* cmdline is NUL-delimited; first string is process name */
    snprintf(pkg_out, pkg_size, "%s", proc_out);
    char *colon = strchr(pkg_out, ':');
    if (colon) *colon = '\0';
}

static void trim_line(char *s) {
    size_t len = strlen(s);
    while (len > 0 && (s[len - 1] == '\n' || s[len - 1] == '\r' || isspace((unsigned char)s[len - 1]))) {
        s[--len] = '\0';
    }
}

static void lookup_rules(
    const char *self_dir,
    const char *proc_name,
    const char *pkg_name,
    char *stock_out,
    size_t stock_size,
    char *custom_out,
    size_t custom_size
) {
    stock_out[0] = '\0';
    custom_out[0] = '\0';

    char rules_path[512];
    snprintf(rules_path, sizeof(rules_path), "%s/klee_rules.conf", self_dir);

    FILE *fp = fopen(rules_path, "r");
    if (!fp) {
        /* Fallback to default path */
        fp = fopen("/vendor/lib64/hw/klee_rules.conf", "r");
        if (!fp) {
            return;
        }
    }

    char line[1024];
    int exact_proc_match = 0;
    while (fgets(line, sizeof(line), fp) != NULL) {
        trim_line(line);
        if (line[0] == '\0' || line[0] == '#') continue;
        char *eq = strchr(line, '=');
        if (!eq) continue;
        *eq = '\0';
        const char *key = line;
        const char *val = eq + 1;
        if (val[0] == '\0') continue;

        if (strcmp(key, "STOCK") == 0) {
            snprintf(stock_out, stock_size, "%s", val);
        } else if (proc_name[0] != '\0' && strcmp(key, proc_name) == 0) {
            snprintf(custom_out, custom_size, "%s", val);
            exact_proc_match = 1;
        } else if (!exact_proc_match && pkg_name[0] != '\0' && strcmp(key, pkg_name) == 0) {
            snprintf(custom_out, custom_size, "%s", val);
        }
    }
    fclose(fp);
}

static void *dlopen_driver_smart(const char *driver_path) {
    /* 1. Try direct dlopen first — works natively in sphal for single-.so drivers (PanVK, Turnip, Mali wrapper) */
    void *handle = dlopen(driver_path, RTLD_NOW | RTLD_LOCAL);
    if (handle) return handle;
    const char *err1 = dlerror();

    /* 2. If driver ships companion .so libs in its own directory, create a shared child namespace of sphal */
    const char *slash = strrchr(driver_path, '/');
    if (!slash || slash == driver_path) {
        LOGW("dlopen(%s) failed: %s", driver_path, err1 ? err1 : "unknown");
        return NULL;
    }

    char drv_dir[512];
    size_t dir_len = (size_t)(slash - driver_path);
    if (dir_len >= sizeof(drv_dir)) {
        LOGW("dlopen(%s) failed (path too long): %s", driver_path, err1 ? err1 : "unknown");
        return NULL;
    }
    memcpy(drv_dir, driver_path, dir_len);
    drv_dir[dir_len] = '\0';
    const char *so_name = slash + 1;

    pfn_android_get_exported_namespace get_ns =
        (pfn_android_get_exported_namespace)dlsym(RTLD_DEFAULT, "android_get_exported_namespace");
    pfn_android_create_namespace create_ns =
        (pfn_android_create_namespace)dlsym(RTLD_DEFAULT, "android_create_namespace");

    if (get_ns && create_ns) {
        struct android_namespace_t *parent_ns = get_ns("sphal");
        if (!parent_ns) parent_ns = get_ns("vendor");
        if (!parent_ns) parent_ns = get_ns("default");
        if (parent_ns) {
            char search_paths[768];
            snprintf(search_paths, sizeof(search_paths), "%s:/vendor/lib64/hw:/vendor/lib64/egl:/vendor/lib64", drv_dir);
            struct android_namespace_t *drv_ns = create_ns(
                "klee_vk_driver",
                search_paths,
                search_paths,
                ANDROID_NAMESPACE_TYPE_SHARED,
                search_paths,
                parent_ns
            );
            if (drv_ns) {
                android_dlextinfo ext;
                memset(&ext, 0, sizeof(ext));
                ext.flags = ANDROID_DLEXT_USE_NAMESPACE;
                ext.library_namespace = drv_ns;
                handle = android_dlopen_ext(so_name, RTLD_NOW | RTLD_LOCAL, &ext);
                if (handle) {
                    LOGI("Loaded %s via child sphal namespace (%s)", so_name, drv_dir);
                    return handle;
                }
                LOGW("android_dlopen_ext(%s) failed: %s (initial dlopen: %s)",
                     so_name, dlerror() ? dlerror() : "unknown", err1 ? err1 : "unknown");
                return NULL;
            }
        }
    }

    LOGW("dlopen(%s) failed: %s", driver_path, err1 ? err1 : "unknown");
    return NULL;
}

/* Adapter for Khronos ICD drivers that export vk_icdGetInstanceProcAddr instead of HMI */
static int icd_adapter_close(struct hw_device_t *dev) {
    if (dev) free(dev);
    atomic_store(&s_custom_active, 0);
    return 0;
}

static int open_via_handle(
    void *handle,
    const char *driver_path,
    const char *id,
    struct hw_device_t **device
) {
    hwvulkan_module_t *target_hmi = (hwvulkan_module_t *)dlsym(handle, "HMI");
    if (target_hmi && target_hmi != &HMI && target_hmi->common.methods && target_hmi->common.methods->open) {
        target_hmi->common.dso = handle;
        return target_hmi->common.methods->open(&target_hmi->common, id, device);
    }

    /* Fallback: Khronos ICD symbol without Android HMI wrapper */
    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)dlsym(handle, "vk_icdGetInstanceProcAddr");
    if (!gipa) gipa = (PFN_vkGetInstanceProcAddr)dlsym(handle, "vkGetInstanceProcAddr");
    if (gipa) {
        PFN_vkEnumerateInstanceExtensionProperties enum_ext =
            (PFN_vkEnumerateInstanceExtensionProperties)gipa(VK_NULL_HANDLE, "vkEnumerateInstanceExtensionProperties");
        PFN_vkCreateInstance create_inst =
            (PFN_vkCreateInstance)gipa(VK_NULL_HANDLE, "vkCreateInstance");
        if (enum_ext && create_inst) {
            hwvulkan_device_t *dev = (hwvulkan_device_t *)calloc(1, sizeof(hwvulkan_device_t));
            if (!dev) return -ENOMEM;
            dev->common.tag = HARDWARE_DEVICE_TAG;
            dev->common.version = HWVULKAN_DEVICE_API_VERSION_0_1;
            dev->common.module = &HMI.common;
            dev->common.close = icd_adapter_close;
            dev->EnumerateInstanceExtensionProperties = enum_ext;
            dev->CreateInstance = create_inst;
            dev->GetInstanceProcAddr = gipa;
            *device = &dev->common;
            LOGI("Adapted Khronos ICD %s to hwvulkan_device_t", driver_path);
            return 0;
        }
    }

    LOGE("Driver %s exports neither HMI nor vk_icdGetInstanceProcAddr!", driver_path);
    return -ENOENT;
}

static int open_stock_driver(
    const char *self_dir,
    const char *stock_path,
    const char *id,
    struct hw_device_t **device
) {
    const char *candidates[4];
    int count = 0;
    char local_stock[512];
    snprintf(local_stock, sizeof(local_stock), "%s/klee_stock_vulkan.so", self_dir);

    if (stock_path && stock_path[0] != '\0') candidates[count++] = stock_path;
    candidates[count++] = local_stock;
    candidates[count++] = "/vendor/lib64/egl/libGLES_mali.so";
    candidates[count++] = "/vendor/lib64/hw/klee_stock_vulkan.so";

    for (int i = 0; i < count; i++) {
        if (!candidates[i] || candidates[i][0] == '\0') continue;
        if (access(candidates[i], R_OK) != 0) continue;
        void *h = dlopen(candidates[i], RTLD_NOW | RTLD_LOCAL);
        if (!h) {
            LOGW("Stock candidate %s dlopen failed: %s", candidates[i], dlerror() ? dlerror() : "unknown");
            continue;
        }
        int rc = open_via_handle(h, candidates[i], id, device);
        if (rc == 0) {
            return 0;
        }
    }

    LOGE("FATAL: No working stock Vulkan HAL candidate found (stock_path=%s)", stock_path ? stock_path : "(null)");
    return -ENODEV;
}

static int klee_proxy_open(
    const struct hw_module_t *module,
    const char *id,
    struct hw_device_t **device
) {
    (void)module;
    if (!id || strcmp(id, HWVULKAN_DEVICE_0) != 0 || !device) {
        return -EINVAL;
    }

    char self_dir[512];
    get_self_dir(self_dir, sizeof(self_dir));

    char proc_name[256];
    char pkg_name[256];
    read_proc_name(proc_name, sizeof(proc_name), pkg_name, sizeof(pkg_name));

    char stock_path[512];
    char custom_path[512];
    lookup_rules(self_dir, proc_name, pkg_name, stock_path, sizeof(stock_path), custom_path, sizeof(custom_path));

    /* Re-entrancy / wrapper-driver passthrough:
     * If we are already inside klee_proxy_open OR a custom driver is already active in this process,
     * any nested/subsequent open() comes from a wrapper driver asking for the underlying stock HAL. */
    if (t_in_open > 0 || atomic_load(&s_custom_active) != 0) {
        LOGI("Wrapper/re-entrant open in %s -> delegating to STOCK (%s)",
             pkg_name[0] ? pkg_name : proc_name, stock_path[0] ? stock_path : "auto");
        return open_stock_driver(self_dir, stock_path, id, device);
    }

    if (custom_path[0] != '\0' && strcmp(custom_path, "SYSTEM") != 0) {
        t_in_open++;
        atomic_store(&s_custom_active, 1);

        LOGI("Matched rule for %s (pid=%d) -> loading %s",
             pkg_name[0] ? pkg_name : proc_name, (int)getpid(), custom_path);

        void *custom_handle = dlopen_driver_smart(custom_path);
        if (custom_handle) {
            int rc = open_via_handle(custom_handle, custom_path, id, device);
            if (rc == 0) {
                t_in_open--;
                LOGI("ACTIVE custom Vulkan driver for %s: %s",
                     pkg_name[0] ? pkg_name : proc_name, custom_path);
                return 0;
            }
            LOGE("Custom driver %s open() failed (rc=%d) -> falling back to STOCK", custom_path, rc);
        } else {
            LOGE("Custom driver %s dlopen failed -> falling back to STOCK", custom_path);
        }

        atomic_store(&s_custom_active, 0);
        t_in_open--;
    }

    return open_stock_driver(self_dir, stock_path, id, device);
}

static hw_module_methods_t s_klee_proxy_methods = {
    .open = klee_proxy_open,
};

/* Exported non-const HMI symbol (libhardware writes HMI.common.dso = handle on load!) */
__attribute__((visibility("default")))
hwvulkan_module_t HMI = {
    .common = {
        .tag = HARDWARE_MODULE_TAG,
        .module_api_version = HWVULKAN_MODULE_API_VERSION_0_1,
        .hal_api_version = HARDWARE_HAL_API_VERSION,
        .id = HWVULKAN_HARDWARE_MODULE_ID,
        .name = "KLEE Vulkan Proxy HAL",
        .author = "KLEE Driver Injector",
        .methods = &s_klee_proxy_methods,
        .dso = NULL,
    },
};
