#include <android/log.h>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <dlfcn.h>
#include <mutex>
#include <set>
#include <string>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <unordered_map>
#include <vector>
#include <vulkan/vulkan.h>

#define WTAG "KLEE-Wrapper"
#define WLOGI(...) __android_log_print(ANDROID_LOG_INFO, WTAG, __VA_ARGS__)
#define WLOGW(...) __android_log_print(ANDROID_LOG_WARN, WTAG, __VA_ARGS__)
#define WLOGE(...) __android_log_print(ANDROID_LOG_ERROR, WTAG, __VA_ARGS__)
#define KLEE_EXPORT __attribute__((visibility("default")))

// ============================================================================
// Standard AOSP LP64 hardware/hwvulkan.h ABI structs
// ============================================================================
#define HARDWARE_MODULE_TAG 0x48574D54u
#define HARDWARE_DEVICE_TAG 0x48574454u
#define HWVULKAN_MODULE_API_VERSION_0_1 0x0001u
#define HWVULKAN_DEVICE_API_VERSION_0_1 0x00010000u

struct klee_hw_module_t;
struct klee_hw_device_t;

struct klee_hw_module_methods_t {
    int (*open)(const klee_hw_module_t *module, const char *id, klee_hw_device_t **device);
};

struct klee_hw_module_t {
    uint32_t tag;
    uint16_t module_api_version;
    uint16_t hal_api_version;
    const char *id;
    const char *name;
    const char *author;
    klee_hw_module_methods_t *methods;
    void *dso;
    uint64_t reserved[32 - 7];
};

struct klee_hw_device_t {
    uint32_t tag;
    uint32_t version;
    klee_hw_module_t *module;
    uint64_t reserved[12];
    int (*close)(klee_hw_device_t *device);
};

struct klee_hwvulkan_device_t {
    klee_hw_device_t common;
    PFN_vkEnumerateInstanceExtensionProperties EnumerateInstanceExtensionProperties;
    PFN_vkCreateInstance CreateInstance;
    PFN_vkGetInstanceProcAddr GetInstanceProcAddr;
};

// ============================================================================
// Embedded 32KB config slot patched directly in-place by KLEE Wrapper Lab
// Keeps exact binary size and 16KB ELF64 alignment!
// ============================================================================
static constexpr size_t kConfigSlotSize = 32768;
static constexpr size_t kConfigMagicLen = 26; // strlen("__KLEE_WRAPPER_CFG_START__")

extern "C" {
extern const char kKleeWrapperEmbeddedConfig[kConfigSlotSize];
__attribute__((visibility("default"), aligned(16), used)) const char kKleeWrapperEmbeddedConfig[kConfigSlotSize] =
    "__KLEE_WRAPPER_CFG_START__";
}

// ============================================================================
// Wrapper Configuration + Minimal Self-Contained JSON Parser
// ============================================================================
struct WrapperConfig {
    std::string wrapperName = "KLEE Vulkan Wrapper";
    std::string targetMode = "STOCK"; // "STOCK" or "CUSTOM"
    std::string targetLib = "";       // stock full path or companion filename
    uint32_t apiVersionOverride = 0;  // 0 = keep target
    std::string spoofDeviceName = "";
    uint32_t spoofVendorId = 0;
    uint32_t spoofDeviceId = 0;
    bool tagDriverInfo = true;
    int wsiPresentMode = -1;          // -1=auto, 0=IMMEDIATE, 1=MAILBOX, 2=FIFO, 3=FIFO_RELAXED
    bool bcnCompat = false;
    bool stripUnsupported = true;
    bool safeShims = true;
    bool clampAnisotropy = false;
    std::vector<std::string> addExtensions;
    std::set<std::string> enableFeatures;
};

static std::string extractJsonString(const std::string &json, const std::string &key) {
    std::string needle = "\"" + key + "\"";
    size_t pos = json.find(needle);
    if (pos == std::string::npos) return "";
    pos = json.find(':', pos + needle.size());
    if (pos == std::string::npos) return "";
    pos++;
    while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) pos++;
    if (pos >= json.size() || json[pos] != '"') return "";
    pos++;
    std::string out;
    while (pos < json.size()) {
        char c = json[pos++];
        if (c == '\\' && pos < json.size()) {
            char esc = json[pos++];
            if (esc == 'n') out.push_back('\n');
            else if (esc == 't') out.push_back('\t');
            else out.push_back(esc);
        } else if (c == '"') {
            break;
        } else {
            out.push_back(c);
        }
    }
    return out;
}

static bool extractJsonBool(const std::string &json, const std::string &key, bool defVal) {
    std::string needle = "\"" + key + "\"";
    size_t pos = json.find(needle);
    if (pos == std::string::npos) return defVal;
    pos = json.find(':', pos + needle.size());
    if (pos == std::string::npos) return defVal;
    pos++;
    while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) pos++;
    if (json.compare(pos, 4, "true") == 0) return true;
    if (json.compare(pos, 5, "false") == 0) return false;
    return defVal;
}

static int64_t extractJsonInt(const std::string &json, const std::string &key, int64_t defVal) {
    std::string needle = "\"" + key + "\"";
    size_t pos = json.find(needle);
    if (pos == std::string::npos) return defVal;
    pos = json.find(':', pos + needle.size());
    if (pos == std::string::npos) return defVal;
    pos++;
    while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) pos++;
    if (pos >= json.size()) return defVal;
    char *endp = nullptr;
    long long val = std::strtoll(json.c_str() + pos, &endp, 0);
    if (endp == json.c_str() + pos) return defVal;
    return static_cast<int64_t>(val);
}

static std::vector<std::string> extractJsonStringArray(const std::string &json, const std::string &key) {
    std::vector<std::string> out;
    std::string needle = "\"" + key + "\"";
    size_t pos = json.find(needle);
    if (pos == std::string::npos) return out;
    pos = json.find('[', pos + needle.size());
    if (pos == std::string::npos) return out;
    pos++;
    while (pos < json.size()) {
        while (pos < json.size() && (std::isspace(static_cast<unsigned char>(json[pos])) || json[pos] == ',')) pos++;
        if (pos >= json.size() || json[pos] == ']') break;
        if (json[pos] != '"') {
            pos++;
            continue;
        }
        pos++;
        std::string item;
        while (pos < json.size()) {
            char c = json[pos++];
            if (c == '\\' && pos < json.size()) item.push_back(json[pos++]);
            else if (c == '"') break;
            else item.push_back(c);
        }
        if (!item.empty()) out.push_back(item);
    }
    return out;
}

static WrapperConfig parseConfigJson(const std::string &json) {
    WrapperConfig c;
    if (json.empty()) return c;
    auto wn = extractJsonString(json, "wrapperName");
    if (!wn.empty()) c.wrapperName = wn;
    auto tm = extractJsonString(json, "targetMode");
    if (!tm.empty()) c.targetMode = tm;
    c.targetLib = extractJsonString(json, "targetLib");
    c.apiVersionOverride = static_cast<uint32_t>(extractJsonInt(json, "apiVersionOverride", 0));
    c.spoofDeviceName = extractJsonString(json, "spoofDeviceName");
    c.spoofVendorId = static_cast<uint32_t>(extractJsonInt(json, "spoofVendorId", 0));
    c.spoofDeviceId = static_cast<uint32_t>(extractJsonInt(json, "spoofDeviceId", 0));
    c.tagDriverInfo = extractJsonBool(json, "tagDriverInfo", true);
    c.wsiPresentMode = static_cast<int>(extractJsonInt(json, "wsiPresentMode", -1));
    c.bcnCompat = extractJsonBool(json, "bcnCompat", false);
    c.stripUnsupported = extractJsonBool(json, "stripUnsupported", true);
    c.safeShims = extractJsonBool(json, "safeShims", true);
    c.clampAnisotropy = extractJsonBool(json, "clampAnisotropy", false);
    c.addExtensions = extractJsonStringArray(json, "addExtensions");
    auto feats = extractJsonStringArray(json, "enableFeatures");
    for (const auto &f : feats) c.enableFeatures.insert(f);
    return c;
}

// ============================================================================
// Runtime Target ICD Loader & State
// ============================================================================
struct TargetDriver {
    void *dlHandle = nullptr;
    klee_hwvulkan_device_t *halDevice = nullptr;
    PFN_vkEnumerateInstanceExtensionProperties enumInstExts = nullptr;
    PFN_vkCreateInstance createInstance = nullptr;
    PFN_vkGetInstanceProcAddr getInstanceProcAddr = nullptr;
    std::string loadedPath;
};

struct PhysDevRealCaps {
    std::set<std::string> realExtensions;
    VkPhysicalDeviceFeatures realFeatures{};
    bool initialized = false;
};

static std::mutex gMutex;
static bool gInitialized = false;
static WrapperConfig gCfg;
static TargetDriver gTarget;
static void *gInjectedStockHandle = nullptr;
static std::string gInjectedStockPath;
static std::unordered_map<VkInstance, PFN_vkGetInstanceProcAddr> gInstanceNextGipa;
static std::unordered_map<VkPhysicalDevice, VkInstance> gPhysToInstance;
static std::unordered_map<VkPhysicalDevice, PhysDevRealCaps> gPhysCaps;
static std::unordered_map<VkDevice, PFN_vkGetDeviceProcAddr> gDeviceNextGdpa;
static std::unordered_map<VkDevice, PFN_vkCreateSwapchainKHR> gDeviceCreateSwapchain;

static std::string getSelfDir() {
    Dl_info info{};
    if (dladdr(reinterpret_cast<const void *>(&kKleeWrapperEmbeddedConfig), &info) != 0 && info.dli_fname) {
        std::string p(info.dli_fname);
        size_t slash = p.rfind('/');
        if (slash != std::string::npos) return p.substr(0, slash);
    }
    return "";
}

static std::string readFileToString(const std::string &path) {
    FILE *fp = std::fopen(path.c_str(), "rb");
    if (!fp) return "";
    std::string out;
    char buf[4096];
    size_t n;
    while ((n = std::fread(buf, 1, sizeof(buf), fp)) > 0) {
        out.append(buf, n);
    }
    std::fclose(fp);
    return out;
}

static std::string readEmbeddedOrSidecarConfigJson() {
    const char *embeddedStart = kKleeWrapperEmbeddedConfig + kConfigMagicLen;
    if (embeddedStart[0] == '{') {
        return std::string(embeddedStart);
    }
    std::string selfDir = getSelfDir();
    if (!selfDir.empty()) {
        std::string sidecar = readFileToString(selfDir + "/klee_wrapper_config.json");
        if (!sidecar.empty()) return sidecar;
    }
    return "";
}

static std::string getSysProp(const char *key) {
    char buf[PROP_VALUE_MAX] = {0};
    int len = __system_property_get(key, buf);
    if (len > 0) return std::string(buf, static_cast<size_t>(len));
    return "";
}

static std::vector<std::string> discoverStockVulkanHals(const std::string &hint) {
    std::vector<std::string> cands;
    std::set<std::string> seen;
    auto push = [&](const std::string &s) {
        if (!s.empty() && seen.insert(s).second) cands.push_back(s);
    };

    if (!hint.empty()) push(hint);

    // 1. System properties (works even when SELinux blocks opendir("/vendor/lib64/hw")!)
    std::vector<std::string> props;
    for (const char *k : {"ro.hardware.vulkan", "ro.board.platform", "ro.hardware"}) {
        std::string v = getSysProp(k);
        if (!v.empty()) props.push_back(v);
    }
    for (const auto &p : props) {
        push("hw/vulkan." + p + ".so");
        push("vulkan." + p + ".so");
        push("/vendor/lib64/hw/vulkan." + p + ".so");
        push("/odm/lib64/hw/vulkan." + p + ".so");
    }

    // 2. Common vendor HAL names resolvable via sphal namespace
    const char *commonNames[] = {
        "hw/vulkan.adreno.so",
        "hw/vulkan.mali.so",
        "hw/vulkan.qcom.so",
        "hw/vulkan.samsung.so",
        "hw/vulkan.sgpu.so",
        "hw/vulkan.powervr.so",
        "vulkan.adreno.so",
        "vulkan.mali.so",
        "vulkan.qcom.so",
        "vulkan.samsung.so",
        "vulkan.sgpu.so",
        "vulkan.powervr.so",
        "/vendor/lib64/egl/libGLES_mali.so"
    };
    for (const char *cn : commonNames) push(cn);

    // 3. Directory scan fallback (for permissive / rooted / older Android environments)
    const char *dirs[] = {
        "/vendor/lib64/hw",
        "/odm/lib64/hw",
        "/system/vendor/lib64/hw"
    };
    for (const char *base : dirs) {
        DIR *d = opendir(base);
        if (!d) continue;
        struct dirent *ent;
        while ((ent = readdir(d)) != nullptr) {
            std::string name(ent->d_name);
            if (name == "." || name == "..") continue;
            std::string full = std::string(base) + "/" + name;
            if (name.rfind("vulkan.", 0) == 0 && name.size() > 3 && name.substr(name.size() - 3) == ".so") {
                push(full);
            } else {
                DIR *sub = opendir(full.c_str());
                if (sub) {
                    struct dirent *se;
                    while ((se = readdir(sub)) != nullptr) {
                        std::string sname(se->d_name);
                        if (sname.rfind("vulkan.", 0) == 0 && sname.size() > 3 && sname.substr(sname.size() - 3) == ".so") {
                            push(full + "/" + sname);
                        }
                    }
                    closedir(sub);
                }
            }
        }
        closedir(d);
    }
    return cands;
}

static bool tryBindTargetHandle(void *handle, const std::string &path, bool closeOnFail) {
    if (!handle) return false;

    // Guard against binding to ourselves (prevents infinite recursion)
    if (dlsym(handle, "klee_wrapper_set_stock_hal") != nullptr) {
        WLOGW("Skipping self handle during target discovery: %s", path.c_str());
        if (closeOnFail) dlclose(handle);
        return false;
    }

    // 1. Standard Android Vulkan HAL (HMI symbol)
    auto *hmi = reinterpret_cast<klee_hw_module_t *>(dlsym(handle, "HMI"));
    if (hmi && hmi->methods && hmi->methods->open) {
        klee_hw_device_t *dev = nullptr;
        int rc = hmi->methods->open(hmi, "vk0", &dev);
        if (rc == 0 && dev) {
            auto *vkDev = reinterpret_cast<klee_hwvulkan_device_t *>(dev);
            if (vkDev->GetInstanceProcAddr) {
                gTarget.dlHandle = handle;
                gTarget.halDevice = vkDev;
                gTarget.enumInstExts = vkDev->EnumerateInstanceExtensionProperties;
                gTarget.createInstance = vkDev->CreateInstance;
                gTarget.getInstanceProcAddr = vkDev->GetInstanceProcAddr;
                gTarget.loadedPath = path;
                WLOGI("Bound target Vulkan HAL via HMI: %s", path.c_str());
                return true;
            }
        } else {
            WLOGW("HMI->methods->open('vk0') failed for %s: rc=%d", path.c_str(), rc);
        }
    }

    // 2. Desktop/Mesa/Turnip ICD entry point
    auto gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(handle, "vk_icdGetInstanceProcAddr"));
    if (!gipa) {
        gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(handle, "vkGetInstanceProcAddr"));
    }
    if (gipa) {
        gTarget.dlHandle = handle;
        gTarget.getInstanceProcAddr = gipa;
        gTarget.createInstance = reinterpret_cast<PFN_vkCreateInstance>(gipa(VK_NULL_HANDLE, "vkCreateInstance"));
        gTarget.enumInstExts = reinterpret_cast<PFN_vkEnumerateInstanceExtensionProperties>(
            gipa(VK_NULL_HANDLE, "vkEnumerateInstanceExtensionProperties")
        );
        gTarget.loadedPath = path;
        WLOGI("Bound target Vulkan ICD via GetInstanceProcAddr: %s", path.c_str());
        return true;
    }

    if (closeOnFail) dlclose(handle);
    return false;
}

extern "C" {

KLEE_EXPORT int klee_wrapper_needs_stock_hal() {
    WrapperConfig cfg = parseConfigJson(readEmbeddedOrSidecarConfigJson());
    return (cfg.targetMode == "CUSTOM" && !cfg.targetLib.empty()) ? 0 : 1;
}

KLEE_EXPORT void klee_wrapper_set_stock_hal(const char *origFilename, void *realStockHandle) {
    std::lock_guard<std::mutex> lock(gMutex);
    gInjectedStockPath = origFilename ? origFilename : "stock-hal";
    gInjectedStockHandle = realStockHandle;
    WLOGI("Received OEM stock HAL from hook_impl: path='%s' handle=%p",
          gInjectedStockPath.c_str(), realStockHandle);
}

} // extern "C"

static void ensureWrapperInitialized() {
    std::lock_guard<std::mutex> lock(gMutex);
    if (gInitialized) return;
    gInitialized = true;

    std::string selfDir = getSelfDir();

    // 1. Load config from embedded .rodata slot first, or sidecar klee_wrapper_config.json
    gCfg = parseConfigJson(readEmbeddedOrSidecarConfigJson());

    WLOGI("Init wrapper='%s' targetMode=%s targetLib='%s' addExts=%zu feats=%zu apiOverride=0x%x wsi=%d bcn=%d",
          gCfg.wrapperName.c_str(), gCfg.targetMode.c_str(), gCfg.targetLib.c_str(),
          gCfg.addExtensions.size(), gCfg.enableFeatures.size(),
          gCfg.apiVersionOverride, gCfg.wsiPresentMode, gCfg.bcnCompat ? 1 : 0);

    // 2. Load custom companion driver if wrapping a Turnip/PanVK/custom .so
    if (gCfg.targetMode == "CUSTOM" && !gCfg.targetLib.empty()) {
        // First try relative name so linker resolves inside driverNs (with sibling .so paths)
        if (gCfg.targetLib[0] != '/') {
            void *hRel = dlopen(gCfg.targetLib.c_str(), RTLD_NOW | RTLD_LOCAL);
            if (tryBindTargetHandle(hRel, gCfg.targetLib, true)) return;
            WLOGW("Relative dlopen('%s') failed (%s), trying full path",
                  gCfg.targetLib.c_str(), dlerror() ? dlerror() : "unknown");
        }
        std::string fullPath = (gCfg.targetLib[0] == '/')
            ? gCfg.targetLib
            : (selfDir.empty() ? gCfg.targetLib : (selfDir + "/" + gCfg.targetLib));
        void *hFull = dlopen(fullPath.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (tryBindTargetHandle(hFull, fullPath, true)) return;
        WLOGW("Failed loading custom target '%s' (%s), falling back to stock HAL",
              fullPath.c_str(), dlerror() ? dlerror() : "unknown");
    }

    // 3. Preferred stock path: exact OEM HAL handle passed by KLEE's hook_impl.cpp
    if (gInjectedStockHandle) {
        if (tryBindTargetHandle(gInjectedStockHandle, gInjectedStockPath, false)) return;
        WLOGW("Injected stock HAL '%s' failed to bind, trying fallback discovery", gInjectedStockPath.c_str());
    }

    // 4. Fallback stock HAL discovery (for external loaders like Winlator/Eden without KLEE hook_impl)
    auto cands = discoverStockVulkanHals(gCfg.targetLib);
    for (const auto &p : cands) {
        void *h = dlopen(p.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (tryBindTargetHandle(h, p, true)) return;
    }

    WLOGE("No target Vulkan HAL/ICD could be loaded!");
}

// ============================================================================
// Safe No-Op Entry-Point Shims (prevents SIGSEGV when apps call shimmed exts)
// ============================================================================
static VKAPI_ATTR void VKAPI_CALL kleeNoOpVoid0() {}
static VKAPI_ATTR VkResult VKAPI_CALL kleeNoOpSuccess() { return VK_SUCCESS; }

static PFN_vkVoidFunction lookupSafeShim(const char *name) {
    if (!name || !gCfg.safeShims) return nullptr;
    static const std::set<std::string> kVoidCmdShims = {
        "vkCmdSetCullModeEXT", "vkCmdSetCullMode",
        "vkCmdSetFrontFaceEXT", "vkCmdSetFrontFace",
        "vkCmdSetPrimitiveTopologyEXT", "vkCmdSetPrimitiveTopology",
        "vkCmdSetViewportWithCountEXT", "vkCmdSetViewportWithCount",
        "vkCmdSetScissorWithCountEXT", "vkCmdSetScissorWithCount",
        "vkCmdBindVertexBuffers2EXT", "vkCmdBindVertexBuffers2",
        "vkCmdSetDepthTestEnableEXT", "vkCmdSetDepthTestEnable",
        "vkCmdSetDepthWriteEnableEXT", "vkCmdSetDepthWriteEnable",
        "vkCmdSetDepthCompareOpEXT", "vkCmdSetDepthCompareOp",
        "vkCmdSetDepthBoundsTestEnableEXT", "vkCmdSetDepthBoundsTestEnable",
        "vkCmdSetStencilTestEnableEXT", "vkCmdSetStencilTestEnable",
        "vkCmdSetStencilOpEXT", "vkCmdSetStencilOp",
        "vkCmdSetRasterizerDiscardEnableEXT", "vkCmdSetRasterizerDiscardEnable",
        "vkCmdSetDepthBiasEnableEXT", "vkCmdSetDepthBiasEnable",
        "vkCmdSetPrimitiveRestartEnableEXT", "vkCmdSetPrimitiveRestartEnable",
        "vkCmdSetPatchControlPointsEXT",
        "vkCmdSetLogicOpEXT",
        "vkCmdSetLogicOpEnableEXT",
        "vkCmdSetPolygonModeEXT",
        "vkCmdSetColorWriteEnableEXT",
        "vkCmdSetVertexInputEXT",
        "vkCmdSetLineStippleEXT", "vkCmdSetLineStippleKHR",
        "vkCmdSetLineRasterizationModeEXT",
        "vkCmdSetDepthClampEnableEXT",
        "vkCmdSetDepthClipEnableEXT",
        "vkCmdSetDepthClipNegativeOneToOneEXT",
        "vkCmdSetProvokingVertexModeEXT",
        "vkCmdSetColorBlendEnableEXT",
        "vkCmdSetColorBlendEquationEXT",
        "vkCmdSetColorWriteMaskEXT",
        "vkCmdSetAlphaToCoverageEnableEXT",
        "vkCmdSetRasterizationSamplesEXT",
        "vkCmdSetSampleMaskEXT",
        "vkCmdBeginTransformFeedbackEXT",
        "vkCmdEndTransformFeedbackEXT",
        "vkCmdBindTransformFeedbackBuffersEXT",
        "vkCmdDrawIndirectByteCountEXT",
        "vkCmdBeginQueryIndexedEXT",
        "vkCmdEndQueryIndexedEXT",
        "vkResetQueryPoolEXT",
        "vkCmdPushDescriptorSetKHR",
        "vkCmdPushDescriptorSetWithTemplateKHR"
    };
    if (kVoidCmdShims.count(name) > 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&kleeNoOpVoid0);
    }
    if (std::strcmp(name, "vkWaitForPresentKHR") == 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&kleeNoOpSuccess);
    }
    return nullptr;
}

// ============================================================================
// Intercepted Vulkan Functions
// ============================================================================
static PFN_vkGetInstanceProcAddr getNextGipa(VkInstance instance) {
    std::lock_guard<std::mutex> lock(gMutex);
    auto it = gInstanceNextGipa.find(instance);
    if (it != gInstanceNextGipa.end() && it->second) return it->second;
    return gTarget.getInstanceProcAddr;
}

static VkInstance getInstanceForPhysDev(VkPhysicalDevice phys) {
    std::lock_guard<std::mutex> lock(gMutex);
    auto it = gPhysToInstance.find(phys);
    if (it != gPhysToInstance.end()) return it->second;
    if (!gInstanceNextGipa.empty()) return gInstanceNextGipa.begin()->first;
    return VK_NULL_HANDLE;
}

static void cacheRealPhysDevCaps(VkPhysicalDevice phys) {
    {
        std::lock_guard<std::mutex> lock(gMutex);
        auto it = gPhysCaps.find(phys);
        if (it != gPhysCaps.end() && it->second.initialized) return;
    }
    VkInstance inst = getInstanceForPhysDev(phys);
    auto gipa = getNextGipa(inst);
    if (!gipa) return;

    PhysDevRealCaps caps;
    auto pfnEnum = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(
        gipa(inst, "vkEnumerateDeviceExtensionProperties")
    );
    if (pfnEnum) {
        uint32_t cnt = 0;
        if (pfnEnum(phys, nullptr, &cnt, nullptr) == VK_SUCCESS && cnt > 0) {
            std::vector<VkExtensionProperties> props(cnt);
            if (pfnEnum(phys, nullptr, &cnt, props.data()) == VK_SUCCESS) {
                for (uint32_t i = 0; i < cnt; ++i) {
                    caps.realExtensions.insert(props[i].extensionName);
                }
            }
        }
    }
    auto pfnFeats = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures>(
        gipa(inst, "vkGetPhysicalDeviceFeatures")
    );
    if (pfnFeats) {
        pfnFeats(phys, &caps.realFeatures);
    }
    caps.initialized = true;
    std::lock_guard<std::mutex> lock(gMutex);
    gPhysCaps[phys] = std::move(caps);
}

static VKAPI_ATTR VkResult VKAPI_CALL wrapEnumerateInstanceVersion(uint32_t *pApiVersion) {
    ensureWrapperInitialized();
    if (!pApiVersion) return VK_ERROR_INITIALIZATION_FAILED;
    if (gCfg.apiVersionOverride != 0) {
        *pApiVersion = gCfg.apiVersionOverride;
        return VK_SUCCESS;
    }
    if (gTarget.getInstanceProcAddr) {
        auto fn = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
            gTarget.getInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion")
        );
        if (fn) return fn(pApiVersion);
    }
    *pApiVersion = VK_API_VERSION_1_3;
    return VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL wrapEnumerateInstanceExtensionProperties(
    const char *pLayerName,
    uint32_t *pPropertyCount,
    VkExtensionProperties *pProperties
) {
    ensureWrapperInitialized();
    if (gTarget.enumInstExts) {
        return gTarget.enumInstExts(pLayerName, pPropertyCount, pProperties);
    }
    if (gTarget.getInstanceProcAddr) {
        auto fn = reinterpret_cast<PFN_vkEnumerateInstanceExtensionProperties>(
            gTarget.getInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceExtensionProperties")
        );
        if (fn) return fn(pLayerName, pPropertyCount, pProperties);
    }
    if (pPropertyCount) *pPropertyCount = 0;
    return VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL wrapCreateInstance(
    const VkInstanceCreateInfo *pCreateInfo,
    const VkAllocationCallbacks *pAllocator,
    VkInstance *pInstance
) {
    ensureWrapperInitialized();
    PFN_vkCreateInstance fn = gTarget.createInstance;
    if (!fn && gTarget.getInstanceProcAddr) {
        fn = reinterpret_cast<PFN_vkCreateInstance>(
            gTarget.getInstanceProcAddr(VK_NULL_HANDLE, "vkCreateInstance")
        );
    }
    if (!fn) return VK_ERROR_INITIALIZATION_FAILED;

    VkResult res = fn(pCreateInfo, pAllocator, pInstance);
    if (res == VK_SUCCESS && pInstance && *pInstance) {
        std::lock_guard<std::mutex> lock(gMutex);
        gInstanceNextGipa[*pInstance] = gTarget.getInstanceProcAddr;
    }
    return res;
}

static VKAPI_ATTR void VKAPI_CALL wrapDestroyInstance(
    VkInstance instance,
    const VkAllocationCallbacks *pAllocator
) {
    auto gipa = getNextGipa(instance);
    if (gipa) {
        auto fn = reinterpret_cast<PFN_vkDestroyInstance>(gipa(instance, "vkDestroyInstance"));
        if (fn) fn(instance, pAllocator);
    }
    std::lock_guard<std::mutex> lock(gMutex);
    gInstanceNextGipa.erase(instance);
}

static VKAPI_ATTR VkResult VKAPI_CALL wrapEnumeratePhysicalDevices(
    VkInstance instance,
    uint32_t *pPhysicalDeviceCount,
    VkPhysicalDevice *pPhysicalDevices
) {
    auto gipa = getNextGipa(instance);
    if (!gipa) return VK_ERROR_INITIALIZATION_FAILED;
    auto fn = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(gipa(instance, "vkEnumeratePhysicalDevices"));
    if (!fn) return VK_ERROR_INITIALIZATION_FAILED;
    VkResult res = fn(instance, pPhysicalDeviceCount, pPhysicalDevices);
    if ((res == VK_SUCCESS || res == VK_INCOMPLETE) && pPhysicalDevices && pPhysicalDeviceCount) {
        std::lock_guard<std::mutex> lock(gMutex);
        for (uint32_t i = 0; i < *pPhysicalDeviceCount; ++i) {
            gPhysToInstance[pPhysicalDevices[i]] = instance;
        }
    }
    return res;
}

static void applyPropertiesOverrides(VkPhysicalDeviceProperties *props) {
    if (!props) return;
    if (gCfg.apiVersionOverride != 0) {
        props->apiVersion = gCfg.apiVersionOverride;
    }
    if (!gCfg.spoofDeviceName.empty()) {
        std::strncpy(props->deviceName, gCfg.spoofDeviceName.c_str(), VK_MAX_PHYSICAL_DEVICE_NAME_SIZE - 1);
        props->deviceName[VK_MAX_PHYSICAL_DEVICE_NAME_SIZE - 1] = '\0';
    }
    if (gCfg.spoofVendorId != 0) props->vendorID = gCfg.spoofVendorId;
    if (gCfg.spoofDeviceId != 0) props->deviceID = gCfg.spoofDeviceId;
    if (gCfg.clampAnisotropy && props->limits.maxSamplerAnisotropy < 16.0f) {
        props->limits.maxSamplerAnisotropy = 16.0f;
    }
}

static VKAPI_ATTR void VKAPI_CALL wrapGetPhysicalDeviceProperties(
    VkPhysicalDevice physicalDevice,
    VkPhysicalDeviceProperties *pProperties
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa) return;
    auto fn = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(gipa(inst, "vkGetPhysicalDeviceProperties"));
    if (fn) fn(physicalDevice, pProperties);
    applyPropertiesOverrides(pProperties);
}

static VKAPI_ATTR void VKAPI_CALL wrapGetPhysicalDeviceProperties2(
    VkPhysicalDevice physicalDevice,
    VkPhysicalDeviceProperties2 *pProperties
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa) return;
    auto fn = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(gipa(inst, "vkGetPhysicalDeviceProperties2"));
    if (!fn) {
        fn = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(gipa(inst, "vkGetPhysicalDeviceProperties2KHR"));
    }
    if (fn) fn(physicalDevice, pProperties);
    if (!pProperties) return;
    applyPropertiesOverrides(&pProperties->properties);

    // Patch VkPhysicalDeviceDriverProperties in pNext chain so Probes & Caps Viewer see our wrapper!
    VkBaseOutStructure *node = reinterpret_cast<VkBaseOutStructure *>(pProperties->pNext);
    while (node) {
        if (node->sType == VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES && gCfg.tagDriverInfo) {
            auto *dp = reinterpret_cast<VkPhysicalDeviceDriverProperties *>(node);
            std::string curInfo(dp->driverInfo);
            std::string tag = "[" + gCfg.wrapperName + "]";
            if (curInfo.find(tag) == std::string::npos) {
                std::string tagged = curInfo.empty() ? tag : (curInfo + " " + tag);
                if (tagged.size() >= VK_MAX_DRIVER_INFO_SIZE) {
                    tagged = tag + " " + curInfo;
                }
                std::strncpy(dp->driverInfo, tagged.c_str(), VK_MAX_DRIVER_INFO_SIZE - 1);
                dp->driverInfo[VK_MAX_DRIVER_INFO_SIZE - 1] = '\0';
            }
            if (!gCfg.spoofDeviceName.empty()) {
                std::strncpy(dp->driverName, gCfg.wrapperName.c_str(), VK_MAX_DRIVER_NAME_SIZE - 1);
                dp->driverName[VK_MAX_DRIVER_NAME_SIZE - 1] = '\0';
            }
        }
        node = node->pNext;
    }
}

static void applyFeatureOverrides(VkPhysicalDeviceFeatures *f) {
    if (!f) return;
    if (gCfg.bcnCompat || gCfg.enableFeatures.count("textureCompressionBC")) f->textureCompressionBC = VK_TRUE;
    if (gCfg.enableFeatures.count("geometryShader")) f->geometryShader = VK_TRUE;
    if (gCfg.enableFeatures.count("tessellationShader")) f->tessellationShader = VK_TRUE;
    if (gCfg.enableFeatures.count("logicOp")) f->logicOp = VK_TRUE;
    if (gCfg.enableFeatures.count("depthClamp")) f->depthClamp = VK_TRUE;
    if (gCfg.enableFeatures.count("depthBiasClamp")) f->depthBiasClamp = VK_TRUE;
    if (gCfg.enableFeatures.count("fillModeNonSolid")) f->fillModeNonSolid = VK_TRUE;
    if (gCfg.enableFeatures.count("wideLines")) f->wideLines = VK_TRUE;
    if (gCfg.enableFeatures.count("multiDrawIndirect")) f->multiDrawIndirect = VK_TRUE;
    if (gCfg.enableFeatures.count("drawIndirectFirstInstance")) f->drawIndirectFirstInstance = VK_TRUE;
    if (gCfg.enableFeatures.count("shaderClipDistance")) f->shaderClipDistance = VK_TRUE;
    if (gCfg.enableFeatures.count("shaderCullDistance")) f->shaderCullDistance = VK_TRUE;
    if (gCfg.enableFeatures.count("shaderInt64")) f->shaderInt64 = VK_TRUE;
    if (gCfg.enableFeatures.count("shaderFloat64")) f->shaderFloat64 = VK_TRUE;
    if (gCfg.enableFeatures.count("shaderInt16")) f->shaderInt16 = VK_TRUE;
    if (gCfg.enableFeatures.count("dualSrcBlend")) f->dualSrcBlend = VK_TRUE;
    if (gCfg.enableFeatures.count("independentBlend")) f->independentBlend = VK_TRUE;
    if (gCfg.enableFeatures.count("vertexPipelineStoresAndAtomics")) f->vertexPipelineStoresAndAtomics = VK_TRUE;
    if (gCfg.enableFeatures.count("fragmentStoresAndAtomics")) f->fragmentStoresAndAtomics = VK_TRUE;
    if (gCfg.enableFeatures.count("robustBufferAccess")) f->robustBufferAccess = VK_TRUE;
    if (gCfg.enableFeatures.count("samplerAnisotropy") || gCfg.clampAnisotropy) f->samplerAnisotropy = VK_TRUE;
}

static bool hasAddedExt(const char *extName) {
    for (const auto &e : gCfg.addExtensions) {
        if (e == extName) return true;
    }
    return false;
}

static VKAPI_ATTR void VKAPI_CALL wrapGetPhysicalDeviceFeatures(
    VkPhysicalDevice physicalDevice,
    VkPhysicalDeviceFeatures *pFeatures
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa) return;
    auto fn = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures>(gipa(inst, "vkGetPhysicalDeviceFeatures"));
    if (fn) fn(physicalDevice, pFeatures);
    applyFeatureOverrides(pFeatures);
}

static VKAPI_ATTR void VKAPI_CALL wrapGetPhysicalDeviceFeatures2(
    VkPhysicalDevice physicalDevice,
    VkPhysicalDeviceFeatures2 *pFeatures
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa) return;
    auto fn = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2>(gipa(inst, "vkGetPhysicalDeviceFeatures2"));
    if (!fn) {
        fn = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures2>(gipa(inst, "vkGetPhysicalDeviceFeatures2KHR"));
    }
    if (fn) fn(physicalDevice, pFeatures);
    if (!pFeatures) return;
    applyFeatureOverrides(&pFeatures->features);

    VkBaseOutStructure *node = reinterpret_cast<VkBaseOutStructure *>(pFeatures->pNext);
    while (node) {
        switch (node->sType) {
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_CUSTOM_BORDER_COLOR_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_custom_border_color")) {
                    auto *s = reinterpret_cast<VkPhysicalDeviceCustomBorderColorFeaturesEXT *>(node);
                    s->customBorderColors = VK_TRUE;
                    s->customBorderColorWithoutFormat = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTENDED_DYNAMIC_STATE_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_extended_dynamic_state")) {
                    reinterpret_cast<VkPhysicalDeviceExtendedDynamicStateFeaturesEXT *>(node)->extendedDynamicState = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTENDED_DYNAMIC_STATE_2_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_extended_dynamic_state2")) {
                    auto *s = reinterpret_cast<VkPhysicalDeviceExtendedDynamicState2FeaturesEXT *>(node);
                    s->extendedDynamicState2 = VK_TRUE;
                    s->extendedDynamicState2LogicOp = VK_TRUE;
                    s->extendedDynamicState2PatchControlPoints = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VERTEX_INPUT_DYNAMIC_STATE_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_vertex_input_dynamic_state")) {
                    reinterpret_cast<VkPhysicalDeviceVertexInputDynamicStateFeaturesEXT *>(node)->vertexInputDynamicState = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TRANSFORM_FEEDBACK_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_transform_feedback")) {
                    auto *s = reinterpret_cast<VkPhysicalDeviceTransformFeedbackFeaturesEXT *>(node);
                    s->transformFeedback = VK_TRUE;
                    s->geometryStreams = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROVOKING_VERTEX_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_provoking_vertex")) {
                    auto *s = reinterpret_cast<VkPhysicalDeviceProvokingVertexFeaturesEXT *>(node);
                    s->provokingVertexLast = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ROBUSTNESS_2_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_robustness2")) {
                    auto *s = reinterpret_cast<VkPhysicalDeviceRobustness2FeaturesEXT *>(node);
                    s->robustBufferAccess2 = VK_TRUE;
                    s->robustImageAccess2 = VK_TRUE;
                    s->nullDescriptor = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_INDEX_TYPE_UINT8_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_index_type_uint8")) {
                    reinterpret_cast<VkPhysicalDeviceIndexTypeUint8FeaturesEXT *>(node)->indexTypeUint8 = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_COLOR_WRITE_ENABLE_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_color_write_enable")) {
                    reinterpret_cast<VkPhysicalDeviceColorWriteEnableFeaturesEXT *>(node)->colorWriteEnable = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DEPTH_CLIP_ENABLE_FEATURES_EXT:
                if (hasAddedExt("VK_EXT_depth_clip_enable")) {
                    reinterpret_cast<VkPhysicalDeviceDepthClipEnableFeaturesEXT *>(node)->depthClipEnable = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES:
                if (hasAddedExt("VK_KHR_dynamic_rendering")) {
                    reinterpret_cast<VkPhysicalDeviceDynamicRenderingFeatures *>(node)->dynamicRendering = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SYNCHRONIZATION_2_FEATURES:
                if (hasAddedExt("VK_KHR_synchronization2")) {
                    reinterpret_cast<VkPhysicalDeviceSynchronization2Features *>(node)->synchronization2 = VK_TRUE;
                }
                break;
            case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_MAINTENANCE_4_FEATURES:
                if (hasAddedExt("VK_KHR_maintenance4")) {
                    reinterpret_cast<VkPhysicalDeviceMaintenance4Features *>(node)->maintenance4 = VK_TRUE;
                }
                break;
            default:
                break;
        }
        node = node->pNext;
    }
}

static bool isBcnFormat(VkFormat fmt) {
    return fmt >= VK_FORMAT_BC1_RGB_UNORM_BLOCK && fmt <= VK_FORMAT_BC7_SRGB_BLOCK;
}

static void applyBcnFormatCompat(VkFormat fmt, VkFormatProperties *fp) {
    if (!gCfg.bcnCompat || !fp || !isBcnFormat(fmt)) return;
    if (fp->optimalTilingFeatures == 0) {
        fp->optimalTilingFeatures =
            VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
            VK_FORMAT_FEATURE_BLIT_SRC_BIT |
            VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT |
            VK_FORMAT_FEATURE_TRANSFER_SRC_BIT |
            VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
    }
}

static VKAPI_ATTR void VKAPI_CALL wrapGetPhysicalDeviceFormatProperties(
    VkPhysicalDevice physicalDevice,
    VkFormat format,
    VkFormatProperties *pFormatProperties
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa) return;
    auto fn = reinterpret_cast<PFN_vkGetPhysicalDeviceFormatProperties>(gipa(inst, "vkGetPhysicalDeviceFormatProperties"));
    if (fn) fn(physicalDevice, format, pFormatProperties);
    applyBcnFormatCompat(format, pFormatProperties);
}

static VKAPI_ATTR void VKAPI_CALL wrapGetPhysicalDeviceFormatProperties2(
    VkPhysicalDevice physicalDevice,
    VkFormat format,
    VkFormatProperties2 *pFormatProperties
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa) return;
    auto fn = reinterpret_cast<PFN_vkGetPhysicalDeviceFormatProperties2>(gipa(inst, "vkGetPhysicalDeviceFormatProperties2"));
    if (!fn) {
        fn = reinterpret_cast<PFN_vkGetPhysicalDeviceFormatProperties2>(gipa(inst, "vkGetPhysicalDeviceFormatProperties2KHR"));
    }
    if (fn) fn(physicalDevice, format, pFormatProperties);
    if (pFormatProperties) applyBcnFormatCompat(format, &pFormatProperties->formatProperties);
}

static VKAPI_ATTR VkResult VKAPI_CALL wrapEnumerateDeviceExtensionProperties(
    VkPhysicalDevice physicalDevice,
    const char *pLayerName,
    uint32_t *pPropertyCount,
    VkExtensionProperties *pProperties
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa) return VK_ERROR_INITIALIZATION_FAILED;
    auto fn = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(
        gipa(inst, "vkEnumerateDeviceExtensionProperties")
    );
    if (!fn) return VK_ERROR_INITIALIZATION_FAILED;

    if (pLayerName != nullptr || gCfg.addExtensions.empty()) {
        return fn(physicalDevice, pLayerName, pPropertyCount, pProperties);
    }

    uint32_t realCount = 0;
    VkResult r = fn(physicalDevice, nullptr, &realCount, nullptr);
    if (r != VK_SUCCESS) return r;

    std::vector<VkExtensionProperties> merged(realCount);
    if (realCount > 0) {
        r = fn(physicalDevice, nullptr, &realCount, merged.data());
        if (r != VK_SUCCESS && r != VK_INCOMPLETE) return r;
        merged.resize(realCount);
    }

    std::set<std::string> present;
    for (const auto &ep : merged) present.insert(ep.extensionName);

    for (const auto &ext : gCfg.addExtensions) {
        if (ext.empty() || present.count(ext) > 0) continue;
        VkExtensionProperties added{};
        std::strncpy(added.extensionName, ext.c_str(), VK_MAX_EXTENSION_NAME_SIZE - 1);
        added.specVersion = 1;
        merged.push_back(added);
        present.insert(ext);
    }

    if (!pProperties) {
        *pPropertyCount = static_cast<uint32_t>(merged.size());
        return VK_SUCCESS;
    }

    uint32_t toCopy = std::min(*pPropertyCount, static_cast<uint32_t>(merged.size()));
    for (uint32_t i = 0; i < toCopy; ++i) {
        pProperties[i] = merged[i];
    }
    *pPropertyCount = toCopy;
    return (toCopy < merged.size()) ? VK_INCOMPLETE : VK_SUCCESS;
}

static VKAPI_ATTR VkResult VKAPI_CALL wrapCreateSwapchainKHR(
    VkDevice device,
    const VkSwapchainCreateInfoKHR *pCreateInfo,
    const VkAllocationCallbacks *pAllocator,
    VkSwapchainKHR *pSwapchain
) {
    PFN_vkCreateSwapchainKHR realFn = nullptr;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        auto it = gDeviceCreateSwapchain.find(device);
        if (it != gDeviceCreateSwapchain.end()) realFn = it->second;
    }
    if (!realFn) return VK_ERROR_INITIALIZATION_FAILED;

    if (pCreateInfo && gCfg.wsiPresentMode >= 0 && gCfg.wsiPresentMode <= 3) {
        VkSwapchainCreateInfoKHR mod = *pCreateInfo;
        mod.presentMode = static_cast<VkPresentModeKHR>(gCfg.wsiPresentMode);
        VkResult r = realFn(device, &mod, pAllocator, pSwapchain);
        if (r == VK_SUCCESS) return r;
    }
    return realFn(device, pCreateInfo, pAllocator, pSwapchain);
}

static VKAPI_ATTR void VKAPI_CALL wrapDestroyDevice(
    VkDevice device,
    const VkAllocationCallbacks *pAllocator
) {
    PFN_vkGetDeviceProcAddr gdpa = nullptr;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        auto it = gDeviceNextGdpa.find(device);
        if (it != gDeviceNextGdpa.end()) gdpa = it->second;
        gDeviceNextGdpa.erase(device);
        gDeviceCreateSwapchain.erase(device);
    }
    if (gdpa) {
        auto fn = reinterpret_cast<PFN_vkDestroyDevice>(gdpa(device, "vkDestroyDevice"));
        if (fn) fn(device, pAllocator);
    }
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL wrapGetDeviceProcAddr(
    VkDevice device,
    const char *pName
) {
    if (!pName) return nullptr;
    if (std::strcmp(pName, "vkGetDeviceProcAddr") == 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetDeviceProcAddr);
    }
    if (std::strcmp(pName, "vkDestroyDevice") == 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapDestroyDevice);
    }
    if (std::strcmp(pName, "vkCreateSwapchainKHR") == 0 && gCfg.wsiPresentMode >= 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapCreateSwapchainKHR);
    }

    PFN_vkGetDeviceProcAddr gdpa = nullptr;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        auto it = gDeviceNextGdpa.find(device);
        if (it != gDeviceNextGdpa.end()) gdpa = it->second;
    }
    PFN_vkVoidFunction real = gdpa ? gdpa(device, pName) : nullptr;
    if (real) return real;
    return lookupSafeShim(pName);
}

static VKAPI_ATTR VkResult VKAPI_CALL wrapCreateDevice(
    VkPhysicalDevice physicalDevice,
    const VkDeviceCreateInfo *pCreateInfo,
    const VkAllocationCallbacks *pAllocator,
    VkDevice *pDevice
) {
    VkInstance inst = getInstanceForPhysDev(physicalDevice);
    auto gipa = getNextGipa(inst);
    if (!gipa || !pCreateInfo) return VK_ERROR_INITIALIZATION_FAILED;
    auto fn = reinterpret_cast<PFN_vkCreateDevice>(gipa(inst, "vkCreateDevice"));
    if (!fn) return VK_ERROR_INITIALIZATION_FAILED;

    cacheRealPhysDevCaps(physicalDevice);
    PhysDevRealCaps caps;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        caps = gPhysCaps[physicalDevice];
    }

    VkDeviceCreateInfo mod = *pCreateInfo;
    std::vector<const char *> filteredExts;
    VkPhysicalDeviceFeatures filteredFeats{};

    if (gCfg.stripUnsupported && caps.initialized) {
        if (pCreateInfo->enabledExtensionCount > 0 && pCreateInfo->ppEnabledExtensionNames) {
            for (uint32_t i = 0; i < pCreateInfo->enabledExtensionCount; ++i) {
                const char *ext = pCreateInfo->ppEnabledExtensionNames[i];
                if (ext && caps.realExtensions.count(ext) > 0) {
                    filteredExts.push_back(ext);
                }
            }
            mod.enabledExtensionCount = static_cast<uint32_t>(filteredExts.size());
            mod.ppEnabledExtensionNames = filteredExts.empty() ? nullptr : filteredExts.data();
        }
        if (pCreateInfo->pEnabledFeatures) {
            const VkBool32 *req = reinterpret_cast<const VkBool32 *>(pCreateInfo->pEnabledFeatures);
            const VkBool32 *avail = reinterpret_cast<const VkBool32 *>(&caps.realFeatures);
            VkBool32 *dst = reinterpret_cast<VkBool32 *>(&filteredFeats);
            constexpr size_t kBoolCount = sizeof(VkPhysicalDeviceFeatures) / sizeof(VkBool32);
            for (size_t i = 0; i < kBoolCount; ++i) {
                dst[i] = (req[i] && avail[i]) ? VK_TRUE : VK_FALSE;
            }
            mod.pEnabledFeatures = &filteredFeats;
        }
    }

    VkResult res = fn(physicalDevice, &mod, pAllocator, pDevice);
    if (res == VK_SUCCESS && pDevice && *pDevice) {
        auto gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(gipa(inst, "vkGetDeviceProcAddr"));
        auto realSwap = gdpa ? reinterpret_cast<PFN_vkCreateSwapchainKHR>(gdpa(*pDevice, "vkCreateSwapchainKHR")) : nullptr;
        std::lock_guard<std::mutex> lock(gMutex);
        gDeviceNextGdpa[*pDevice] = gdpa;
        if (realSwap) gDeviceCreateSwapchain[*pDevice] = realSwap;
    }
    return res;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL wrapGetInstanceProcAddr(
    VkInstance instance,
    const char *pName
) {
    ensureWrapperInitialized();
    if (!pName) return nullptr;

    if (std::strcmp(pName, "vkGetInstanceProcAddr") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetInstanceProcAddr);
    if (std::strcmp(pName, "vkEnumerateInstanceVersion") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapEnumerateInstanceVersion);
    if (std::strcmp(pName, "vkEnumerateInstanceExtensionProperties") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapEnumerateInstanceExtensionProperties);
    if (std::strcmp(pName, "vkCreateInstance") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapCreateInstance);
    if (std::strcmp(pName, "vkDestroyInstance") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapDestroyInstance);
    if (std::strcmp(pName, "vkEnumeratePhysicalDevices") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapEnumeratePhysicalDevices);
    if (std::strcmp(pName, "vkGetPhysicalDeviceProperties") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetPhysicalDeviceProperties);
    if (std::strcmp(pName, "vkGetPhysicalDeviceProperties2") == 0 || std::strcmp(pName, "vkGetPhysicalDeviceProperties2KHR") == 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetPhysicalDeviceProperties2);
    }
    if (std::strcmp(pName, "vkGetPhysicalDeviceFeatures") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetPhysicalDeviceFeatures);
    if (std::strcmp(pName, "vkGetPhysicalDeviceFeatures2") == 0 || std::strcmp(pName, "vkGetPhysicalDeviceFeatures2KHR") == 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetPhysicalDeviceFeatures2);
    }
    if (std::strcmp(pName, "vkGetPhysicalDeviceFormatProperties") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetPhysicalDeviceFormatProperties);
    if (std::strcmp(pName, "vkGetPhysicalDeviceFormatProperties2") == 0 || std::strcmp(pName, "vkGetPhysicalDeviceFormatProperties2KHR") == 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetPhysicalDeviceFormatProperties2);
    }
    if (std::strcmp(pName, "vkEnumerateDeviceExtensionProperties") == 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapEnumerateDeviceExtensionProperties);
    }
    if (std::strcmp(pName, "vkCreateDevice") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapCreateDevice);
    if (std::strcmp(pName, "vkGetDeviceProcAddr") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapGetDeviceProcAddr);
    if (std::strcmp(pName, "vkDestroyDevice") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&wrapDestroyDevice);
    if (std::strcmp(pName, "vkCreateSwapchainKHR") == 0 && gCfg.wsiPresentMode >= 0) {
        return reinterpret_cast<PFN_vkVoidFunction>(&wrapCreateSwapchainKHR);
    }

    auto gipa = getNextGipa(instance);
    PFN_vkVoidFunction real = gipa ? gipa(instance, pName) : nullptr;
    if (real) return real;
    return lookupSafeShim(pName);
}

// ============================================================================
// Exported ICD + Android Vulkan HAL (HMI) Entry Points
// ============================================================================
static int halCloseDevice(klee_hw_device_t *dev) {
    delete reinterpret_cast<klee_hwvulkan_device_t *>(dev);
    return 0;
}

static int halOpenDevice(const klee_hw_module_t *module, const char *id, klee_hw_device_t **device) {
    if (!id || std::strcmp(id, "vk0") != 0 || !device) return -22; // -EINVAL
    ensureWrapperInitialized();
    if (!gTarget.getInstanceProcAddr) return -19; // -ENODEV

    auto *dev = new klee_hwvulkan_device_t{};
    dev->common.tag = HARDWARE_DEVICE_TAG;
    dev->common.version = HWVULKAN_DEVICE_API_VERSION_0_1;
    dev->common.module = const_cast<klee_hw_module_t *>(module);
    dev->common.close = &halCloseDevice;
    dev->EnumerateInstanceExtensionProperties = &wrapEnumerateInstanceExtensionProperties;
    dev->CreateInstance = &wrapCreateInstance;
    dev->GetInstanceProcAddr = &wrapGetInstanceProcAddr;

    *device = &dev->common;
    return 0;
}

static klee_hw_module_methods_t gHalMethods = {
    .open = &halOpenDevice
};

extern "C" {

KLEE_EXPORT klee_hw_module_t HMI = {
    .tag = HARDWARE_MODULE_TAG,
    .module_api_version = HWVULKAN_MODULE_API_VERSION_0_1,
    .hal_api_version = 0,
    .id = "vulkan",
    .name = "KLEE Vulkan Wrapper HAL",
    .author = "KLEE Driver Injector",
    .methods = &gHalMethods,
    .dso = nullptr,
    .reserved = {0}
};

KLEE_EXPORT VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vk_icdGetInstanceProcAddr(
    VkInstance instance,
    const char *pName
) {
    return wrapGetInstanceProcAddr(instance, pName);
}

KLEE_EXPORT VKAPI_ATTR VkResult VKAPI_CALL vk_icdNegotiateLoaderICDInterfaceVersion(
    uint32_t *pSupportedVersion
) {
    if (!pSupportedVersion) return VK_ERROR_INITIALIZATION_FAILED;
    if (*pSupportedVersion > 5) *pSupportedVersion = 5;
    return VK_SUCCESS;
}

} // extern "C"
