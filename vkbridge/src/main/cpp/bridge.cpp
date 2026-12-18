#include "hooks.h"
#include "trace.h"

#include <adrenotools/driver.h>
#include <android/log.h>
#include <android_linker_ns.h>
#include <cerrno>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <dlfcn.h>
#include <jni.h>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <unistd.h>
#include <vector>
#include <vulkan/vulkan.h>

#define TAG "KLEE-Bridge"
#define LOGI(...) kleetrace::logf(TAG, ANDROID_LOG_INFO, __VA_ARGS__)
#define LOGW(...) kleetrace::logf(TAG, ANDROID_LOG_WARN, __VA_ARGS__)
#define LOGE(...) kleetrace::logf(TAG, ANDROID_LOG_ERROR, __VA_ARGS__)

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * /* vm */, void * /* reserved */) {
    return JNI_VERSION_1_6;
}

static std::string jstrToStd(JNIEnv *env, jstring s) {
    if (!s) return "";
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

static std::string ensureTrailingSlash(std::string p) {
    if (!p.empty() && p.back() != '/') p.push_back('/');
    return p;
}

static std::string sanitizeField(const char *s) {
    if (!s) return "";
    std::string out(s);
    for (char &ch : out) {
        if (ch == '|' || ch == '\n' || ch == '\r') ch = ' ';
    }
    return out;
}

static bool file_exists_log(const std::string &path, const char *label) {
    struct stat st{};
    if (stat(path.c_str(), &st) == 0) {
        return true;
    }
    LOGE("Missing/inaccessible %s (%s): errno=%d (%s)", label, path.c_str(), errno, strerror(errno));
    return false;
}

static bool check_and_set_crash_guard(const std::string &pkgDataDir) {
    std::string filesDir = pkgDataDir + "/files";
    mkdir(filesDir.c_str(), 0755);
    std::string flagPath = filesDir + "/klee_vk_crash_flag";
    struct stat st{};
    if (stat(flagPath.c_str(), &st) == 0) {
        LOGW("Crash guard triggered (%s) — falling back to stock Vulkan for this launch.", flagPath.c_str());
        unlink(flagPath.c_str());
        return false;
    }
    FILE *fp = fopen(flagPath.c_str(), "w");
    if (fp) {
        fputs("init", fp);
        fclose(fp);
    }
    return true;
}

static void clear_crash_guard_file(const std::string &pkgDataDir) {
    if (!pkgDataDir.empty()) {
        unlink((pkgDataDir + "/files/klee_vk_crash_flag").c_str());
    }
}

static void *open_with_adrenotools(
    const std::string &tempDir,
    const std::string &hookLibDir,
    const std::string &driverDir,
    const std::string &driverName,
    const std::string &fileRedirectDir,
    bool verboseLog
) {
    std::string tDir = ensureTrailingSlash(tempDir);
    std::string dDir = ensureTrailingSlash(driverDir);
    std::string rDir = ensureTrailingSlash(fileRedirectDir);

    if (verboseLog) {
        bool nsOk = linkernsbypass_load_status();
        LOGI("precheck: linkernsbypass=%d driver=%s%s hookLibDir=%s redirectDir=%s",
             nsOk ? 1 : 0, dDir.c_str(), driverName.c_str(), hookLibDir.c_str(), rDir.c_str());
        file_exists_log(dDir + driverName, "customDriver");
        file_exists_log(hookLibDir + "/libhook_impl.so", "libhook_impl.so");
        file_exists_log(hookLibDir + "/libmain_hook.so", "libmain_hook.so");
        file_exists_log(hookLibDir + "/libfile_redirect_hook.so", "libfile_redirect_hook.so");
        if (!rDir.empty()) file_exists_log(rDir, "fileRedirectDir");
    }

    void *handle = nullptr;

    if (!rDir.empty()) {
        handle = adrenotools_open_libvulkan(
            RTLD_NOW | RTLD_LOCAL,
            ADRENOTOOLS_DRIVER_CUSTOM | ADRENOTOOLS_DRIVER_FILE_REDIRECT,
            tDir.empty() ? nullptr : tDir.c_str(),
            hookLibDir.c_str(),
            dDir.c_str(),
            driverName.c_str(),
            rDir.c_str(),
            nullptr
        );
    }

    if (!handle) {
        const char *e1 = dlerror();
        if (verboseLog) {
            LOGW("adrenotools_open_libvulkan(CUSTOM|FILE_REDIRECT) returned null (%s), trying CUSTOM-only...",
                 e1 ? e1 : "no dlerror");
        }
        handle = adrenotools_open_libvulkan(
            RTLD_NOW | RTLD_LOCAL,
            ADRENOTOOLS_DRIVER_CUSTOM,
            tDir.empty() ? nullptr : tDir.c_str(),
            hookLibDir.c_str(),
            dDir.c_str(),
            driverName.c_str(),
            nullptr,
            nullptr
        );
    }

    return handle;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_klee_driverinjector_bootstrap_KleeVulkanAppComponentFactory_nativeSetEnv(
    JNIEnv *env,
    jclass /* clazz */,
    jstring key,
    jstring value
) {
    std::string k = jstrToStd(env, key);
    std::string v = jstrToStd(env, value);
    if (k.empty() || k.find('=') != std::string::npos) {
        return JNI_FALSE;
    }
    int rc = setenv(k.c_str(), v.c_str(), 1);
    if (rc == 0) {
        __android_log_print(ANDROID_LOG_INFO, TAG, "setenv %s=%s", k.c_str(), v.c_str());
        return JNI_TRUE;
    }
    __android_log_print(ANDROID_LOG_WARN, TAG, "setenv(%s) failed: errno=%d", k.c_str(), errno);
    return JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_klee_driverinjector_bootstrap_KleeVulkanAppComponentFactory_nativeReplaceStaticObjectField(
    JNIEnv *env,
    jclass /* clazz */,
    jclass targetClass,
    jstring fieldName,
    jstring fieldSig,
    jobject newValue
) {
    if (!targetClass || !fieldName || !fieldSig) return JNI_FALSE;
    std::string name = jstrToStd(env, fieldName);
    std::string sig = jstrToStd(env, fieldSig);
    jfieldID fid = env->GetStaticFieldID(targetClass, name.c_str(), sig.c_str());
    if (env->ExceptionCheck() || !fid) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    env->SetStaticObjectField(targetClass, fid, newValue);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_klee_driverinjector_bootstrap_KleeVulkanAppComponentFactory_nativeReplaceObjectField(
    JNIEnv *env,
    jclass /* clazz */,
    jobject targetObj,
    jstring fieldName,
    jstring fieldSig,
    jobject newValue
) {
    if (!targetObj || !fieldName || !fieldSig) return JNI_FALSE;
    jclass targetClass = env->GetObjectClass(targetObj);
    if (!targetClass) return JNI_FALSE;
    std::string name = jstrToStd(env, fieldName);
    std::string sig = jstrToStd(env, fieldSig);
    jfieldID fid = env->GetFieldID(targetClass, name.c_str(), sig.c_str());
    if (env->ExceptionCheck() || !fid) {
        env->ExceptionClear();
        env->DeleteLocalRef(targetClass);
        return JNI_FALSE;
    }
    env->SetObjectField(targetObj, fid, newValue);
    env->DeleteLocalRef(targetClass);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_klee_driverinjector_bootstrap_KleeVulkanAppComponentFactory_nativeInit(
    JNIEnv *env,
    jclass /* clazz */,
    jstring pkgDataDir,
    jstring pkgCodeDir,
    jstring tempDir,
    jstring hookLibDir,
    jstring customDriverDir,
    jstring customDriverName,
    jstring fileRedirectDir
) {
    std::string pkgDataDirStr = jstrToStd(env, pkgDataDir);
    std::string pkgCodeDirStr = jstrToStd(env, pkgCodeDir);
    std::string tempDirStr = jstrToStd(env, tempDir);
    std::string hookLibDirStr = jstrToStd(env, hookLibDir);
    std::string driverDirStr = jstrToStd(env, customDriverDir);
    std::string driverNameStr = jstrToStd(env, customDriverName);
    std::string redirectDirStr = jstrToStd(env, fileRedirectDir);

    kleetrace::init(pkgDataDirStr);
    LOGI("nativeInit starting (pid=%d, uid=%d)", static_cast<int>(getpid()), static_cast<int>(getuid()));

    if (!check_and_set_crash_guard(pkgDataDirStr)) {
        return JNI_FALSE;
    }

    void *vkHandle = open_with_adrenotools(
        tempDirStr,
        hookLibDirStr,
        driverDirStr,
        driverNameStr,
        redirectDirStr,
        true
    );

    if (!vkHandle) {
        const char *err = dlerror();
        LOGE("adrenotools_open_libvulkan FAILED for %s/%s: %s",
             driverDirStr.c_str(), driverNameStr.c_str(), err ? err : "unknown");
        clear_crash_guard_file(pkgDataDirStr);
        return JNI_FALSE;
    }

    LOGI("adrenotools_open_libvulkan SUCCEEDED! handle=%p", vkHandle);

    auto pfn_gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(vkHandle, "vkGetInstanceProcAddr"));
    if (pfn_gipa) {
        auto pfn_enum = reinterpret_cast<PFN_vkEnumerateInstanceExtensionProperties>(
            pfn_gipa(VK_NULL_HANDLE, "vkEnumerateInstanceExtensionProperties")
        );
        if (pfn_enum) {
            uint32_t count = 0;
            pfn_enum(nullptr, &count, nullptr);
            LOGI("Pre-warmed custom Vulkan ICD: %u instance extensions", count);
        }
        auto pfn_ver = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
            pfn_gipa(VK_NULL_HANDLE, "vkEnumerateInstanceVersion")
        );
        if (pfn_ver) {
            uint32_t ver = 0;
            if (pfn_ver(&ver) == VK_SUCCESS) {
                LOGI("Custom Vulkan instance version: %u.%u.%u",
                     VK_API_VERSION_MAJOR(ver), VK_API_VERSION_MINOR(ver), VK_API_VERSION_PATCH(ver));
            }
        }
    } else {
        LOGE("vkGetInstanceProcAddr NOT found in vkHandle!");
    }

    if (!init_hooks(vkHandle, pkgDataDirStr.c_str(), pkgCodeDirStr.c_str(), driverNameStr.c_str())) {
        LOGE("init_hooks FAILED!");
        clear_crash_guard_file(pkgDataDirStr);
        return JNI_FALSE;
    }

    clear_crash_guard_file(pkgDataDirStr);
    LOGI("KLEE AdrenoTools pipeline ACTIVE for %s", driverNameStr.c_str());
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_klee_driverinjector_bootstrap_KleeVulkanAppComponentFactory_nativeRefreshHooks(
    JNIEnv * /* env */,
    jclass /* clazz */
) {
    refresh_hooks();
}

extern "C" JNIEXPORT void JNICALL
Java_dev_klee_driverinjector_bootstrap_KleeVulkanAppComponentFactory_nativeClearCrashGuard(
    JNIEnv *env,
    jclass /* clazz */,
    jstring pkgDataDir
) {
    std::string dir = jstrToStd(env, pkgDataDir);
    clear_crash_guard_file(dir);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_klee_driverinjector_AdrenoToolsProbe_nativeProbeDriver(
    JNIEnv *env,
    jobject /* thiz */,
    jstring tempDir,
    jstring hookLibDir,
    jstring customDriverDir,
    jstring customDriverName,
    jstring fileRedirectDir
) {
    auto t0 = std::chrono::steady_clock::now();
    std::string tempDirStr = jstrToStd(env, tempDir);
    std::string hookLibDirStr = jstrToStd(env, hookLibDir);
    std::string driverDirStr = jstrToStd(env, customDriverDir);
    std::string driverNameStr = jstrToStd(env, customDriverName);
    std::string redirectDirStr = jstrToStd(env, fileRedirectDir);

    __android_log_print(ANDROID_LOG_INFO, TAG, "AdrenoToolsProbe: testing %s/%s (hookLibDir=%s)",
                        driverDirStr.c_str(), driverNameStr.c_str(), hookLibDirStr.c_str());

    std::string statusFilePath;
    if (!redirectDirStr.empty()) {
        statusFilePath = ensureTrailingSlash(redirectDirStr) + "klee_hook_status.txt";
        unlink(statusFilePath.c_str());
    }

    auto readHookStatus = [&]() -> std::string {
        if (statusFilePath.empty()) return "";
        FILE *fp = fopen(statusFilePath.c_str(), "rb");
        if (!fp) return "";
        std::string out;
        char buf[512];
        size_t n;
        while ((n = fread(buf, 1, sizeof(buf), fp)) > 0) out.append(buf, n);
        fclose(fp);
        return sanitizeField(out.c_str());
    };

    void *vkHandle = open_with_adrenotools(
        tempDirStr,
        hookLibDirStr,
        driverDirStr,
        driverNameStr,
        redirectDirStr,
        false
    );
    if (!vkHandle) {
        const char *err = dlerror();
        std::string msg = std::string("ERR|adrenotools_open_libvulkan falhou: ") + (err ? err : "handle nulo");
        return env->NewStringUTF(msg.c_str());
    }

    auto pfn_gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(vkHandle, "vkGetInstanceProcAddr"));
    if (!pfn_gipa) {
        return env->NewStringUTF("ERR|vkGetInstanceProcAddr não encontrado na biblioteca");
    }

    auto pfn_create = reinterpret_cast<PFN_vkCreateInstance>(pfn_gipa(VK_NULL_HANDLE, "vkCreateInstance"));
    if (!pfn_create) {
        return env->NewStringUTF("ERR|vkCreateInstance não encontrado na biblioteca");
    }

    uint32_t loaderApi = VK_API_VERSION_1_1;
    auto pfn_instVer = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(pfn_gipa(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
    if (pfn_instVer) {
        uint32_t ver = 0;
        if (pfn_instVer(&ver) == VK_SUCCESS && ver >= VK_API_VERSION_1_0) {
            loaderApi = ver;
        }
    }

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "KLEE-Driver-Injector-Probe";
    appInfo.applicationVersion = VK_MAKE_VERSION(1, 0, 0);
    appInfo.pEngineName = "KLEE";
    appInfo.engineVersion = VK_MAKE_VERSION(1, 0, 0);
    appInfo.apiVersion = loaderApi;

    VkInstanceCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ci.pApplicationInfo = &appInfo;

    VkInstance instance = VK_NULL_HANDLE;
    VkResult res = pfn_create(&ci, nullptr, &instance);
    if (res != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        appInfo.apiVersion = VK_API_VERSION_1_0;
        res = pfn_create(&ci, nullptr, &instance);
    }
    if (res != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        std::string hs = readHookStatus();
        std::ostringstream oss;
        oss << "ERR|vkCreateInstance falhou (VkResult=" << static_cast<int>(res) << ")";
        if (!hs.empty()) oss << " [" << hs << "]";
        return env->NewStringUTF(oss.str().c_str());
    }

    std::string hookStatus = readHookStatus();
    if (hookStatus.find("LOAD=FALLBACK") != std::string::npos) {
        auto pfn_d = reinterpret_cast<PFN_vkDestroyInstance>(pfn_gipa(instance, "vkDestroyInstance"));
        if (pfn_d) pfn_d(instance, nullptr);
        std::string msg = "ERR|Driver customizado falhou ao carregar (caiu em fallback nativo): " + hookStatus;
        return env->NewStringUTF(msg.c_str());
    }

    auto pfn_destroy = reinterpret_cast<PFN_vkDestroyInstance>(pfn_gipa(instance, "vkDestroyInstance"));
    auto pfn_enumDevs = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(pfn_gipa(instance, "vkEnumeratePhysicalDevices"));
    auto pfn_getProps = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(pfn_gipa(instance, "vkGetPhysicalDeviceProperties"));
    auto pfn_getProps2 = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(pfn_gipa(instance, "vkGetPhysicalDeviceProperties2"));
    auto pfn_enumDevExt = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(pfn_gipa(instance, "vkEnumerateDeviceExtensionProperties"));

    if (!pfn_enumDevs || !pfn_getProps) {
        if (pfn_destroy) pfn_destroy(instance, nullptr);
        return env->NewStringUTF("ERR|vkEnumeratePhysicalDevices/vkGetPhysicalDeviceProperties ausentes");
    }

    uint32_t devCount = 0;
    res = pfn_enumDevs(instance, &devCount, nullptr);
    if (res != VK_SUCCESS || devCount == 0) {
        if (pfn_destroy) pfn_destroy(instance, nullptr);
        std::ostringstream oss;
        oss << "ERR|Nenhuma GPU física encontrada pelo driver (VkResult=" << static_cast<int>(res) << ", count=" << devCount << ")";
        if (!hookStatus.empty()) oss << " [" << hookStatus << "]";
        return env->NewStringUTF(oss.str().c_str());
    }

    std::vector<VkPhysicalDevice> devs(devCount);
    pfn_enumDevs(instance, &devCount, devs.data());
    VkPhysicalDevice gpu = devs[0];

    VkPhysicalDeviceProperties props{};
    pfn_getProps(gpu, &props);

    std::string drvName;
    std::string drvInfo;
    uint32_t drvId = 0;

    if (pfn_getProps2 && props.apiVersion >= VK_API_VERSION_1_1) {
        VkPhysicalDeviceDriverProperties drvProps{};
        drvProps.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
        VkPhysicalDeviceProperties2 props2{};
        props2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        props2.pNext = &drvProps;
        pfn_getProps2(gpu, &props2);
        drvName = sanitizeField(drvProps.driverName);
        drvInfo = sanitizeField(drvProps.driverInfo);
        drvId = static_cast<uint32_t>(drvProps.driverID);
    }

    uint32_t extCount = 0;
    std::string extCsv;
    if (pfn_enumDevExt) {
        if (pfn_enumDevExt(gpu, nullptr, &extCount, nullptr) == VK_SUCCESS && extCount > 0) {
            std::vector<VkExtensionProperties> extList(extCount);
            if (pfn_enumDevExt(gpu, nullptr, &extCount, extList.data()) == VK_SUCCESS) {
                extList.resize(extCount);
                for (size_t i = 0; i < extList.size(); ++i) {
                    if (i > 0) extCsv.push_back(',');
                    extCsv += extList[i].extensionName;
                }
            }
        }
    }

    if (pfn_destroy) {
        pfn_destroy(instance, nullptr);
    }

    auto t1 = std::chrono::steady_clock::now();
    long long elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();

    uint32_t apiMaj = VK_API_VERSION_MAJOR(props.apiVersion);
    uint32_t apiMin = VK_API_VERSION_MINOR(props.apiVersion);
    uint32_t apiPat = VK_API_VERSION_PATCH(props.apiVersion);

    std::ostringstream oss;
    oss << "OK|"
        << sanitizeField(props.deviceName) << "|"
        << apiMaj << "." << apiMin << "." << apiPat << "|"
        << props.driverVersion << "|"
        << drvName << "|"
        << drvInfo << "|"
        << drvId << "|"
        << extCount << "|"
        << elapsedMs << "|"
        << extCsv << "|"
        << hookStatus;

    std::string result = oss.str();
    __android_log_print(ANDROID_LOG_INFO, TAG, "AdrenoToolsProbe result: gpu=%s api=%u.%u.%u exts=%u hook=%s",
                        props.deviceName, apiMaj, apiMin, apiPat, extCount, hookStatus.c_str());
    return env->NewStringUTF(result.c_str());
}

static std::string jsonEscape(const char *s) {
    if (!s) return "";
    std::string out;
    for (const char *p = s; *p; ++p) {
        char c = *p;
        if (c == '"') out += "\\\"";
        else if (c == '\\') out += "\\\\";
        else if (c == '\n') out += "\\n";
        else if (c == '\r') out += "\\r";
        else if (c == '\t') out += "\\t";
        else if (static_cast<unsigned char>(c) >= 0x20) out.push_back(c);
    }
    return out;
}

static std::string findStockVulkanHalPath() {
    const char *dirs[] = {"/vendor/lib64/hw", "/odm/lib64/hw", "/system/vendor/lib64/hw"};
    for (const char *base : dirs) {
        DIR *d = opendir(base);
        if (!d) continue;
        struct dirent *ent;
        std::string found;
        while ((ent = readdir(d)) != nullptr) {
            std::string name(ent->d_name);
            if (name == "." || name == "..") continue;
            std::string full = std::string(base) + "/" + name;
            if (name.rfind("vulkan.", 0) == 0 && name.size() > 3 && name.substr(name.size() - 3) == ".so") {
                found = full;
                break;
            }
            DIR *sub = opendir(full.c_str());
            if (sub) {
                struct dirent *se;
                while ((se = readdir(sub)) != nullptr) {
                    std::string sname(se->d_name);
                    if (sname.rfind("vulkan.", 0) == 0 && sname.size() > 3 && sname.substr(sname.size() - 3) == ".so") {
                        found = full + "/" + sname;
                        break;
                    }
                }
                closedir(sub);
                if (!found.empty()) break;
            }
        }
        closedir(d);
        if (!found.empty()) return found;
    }
    char prop[PROP_VALUE_MAX] = {0};
    if (__system_property_get("ro.hardware.vulkan", prop) > 0 && prop[0] != '\0') {
        return std::string("hw/vulkan.") + prop + ".so";
    }
    if (__system_property_get("ro.board.platform", prop) > 0 && prop[0] != '\0') {
        return std::string("hw/vulkan.") + prop + ".so";
    }
    return "";
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_klee_driverinjector_StockVulkanInspector_nativeInspectStockVulkan(
    JNIEnv *env,
    jobject /* thiz */
) {
    void *vkLib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!vkLib) vkLib = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!vkLib) {
        return env->NewStringUTF("{\"error\":\"Falha ao abrir libvulkan.so nativo\"}");
    }

    auto pfn_gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(vkLib, "vkGetInstanceProcAddr"));
    if (!pfn_gipa) {
        return env->NewStringUTF("{\"error\":\"vkGetInstanceProcAddr ausente no libvulkan.so\"}");
    }

    auto pfn_create = reinterpret_cast<PFN_vkCreateInstance>(pfn_gipa(VK_NULL_HANDLE, "vkCreateInstance"));
    if (!pfn_create) {
        return env->NewStringUTF("{\"error\":\"vkCreateInstance ausente\"}");
    }

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "KleeStockInspector";
    appInfo.apiVersion = VK_API_VERSION_1_3;

    VkInstanceCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ci.pApplicationInfo = &appInfo;

    VkInstance instance = VK_NULL_HANDLE;
    VkResult res = pfn_create(&ci, nullptr, &instance);
    if (res != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        appInfo.apiVersion = VK_API_VERSION_1_1;
        res = pfn_create(&ci, nullptr, &instance);
    }
    if (res != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        appInfo.apiVersion = VK_API_VERSION_1_0;
        res = pfn_create(&ci, nullptr, &instance);
    }
    if (res != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        std::ostringstream err;
        err << "{\"error\":\"vkCreateInstance falhou (VkResult=" << static_cast<int>(res) << ")\"}";
        return env->NewStringUTF(err.str().c_str());
    }

    auto pfn_enumDevs = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(pfn_gipa(instance, "vkEnumeratePhysicalDevices"));
    auto pfn_getProps = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(pfn_gipa(instance, "vkGetPhysicalDeviceProperties"));
    auto pfn_getProps2 = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(pfn_gipa(instance, "vkGetPhysicalDeviceProperties2"));
    auto pfn_getFeats = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures>(pfn_gipa(instance, "vkGetPhysicalDeviceFeatures"));
    auto pfn_enumExt = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(pfn_gipa(instance, "vkEnumerateDeviceExtensionProperties"));
    auto pfn_destroy = reinterpret_cast<PFN_vkDestroyInstance>(pfn_gipa(instance, "vkDestroyInstance"));

    uint32_t devCount = 0;
    if (!pfn_enumDevs || pfn_enumDevs(instance, &devCount, nullptr) != VK_SUCCESS || devCount == 0) {
        if (pfn_destroy) pfn_destroy(instance, nullptr);
        return env->NewStringUTF("{\"error\":\"Nenhuma GPU Vulkan nativa encontrada\"}");
    }

    std::vector<VkPhysicalDevice> devs(devCount);
    pfn_enumDevs(instance, &devCount, devs.data());
    VkPhysicalDevice gpu = devs[0];

    VkPhysicalDeviceProperties props{};
    if (pfn_getProps) pfn_getProps(gpu, &props);

    std::string drvName;
    std::string drvInfo;
    if (pfn_getProps2 && props.apiVersion >= VK_API_VERSION_1_1) {
        VkPhysicalDeviceDriverProperties dp{};
        dp.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
        VkPhysicalDeviceProperties2 p2{};
        p2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        p2.pNext = &dp;
        pfn_getProps2(gpu, &p2);
        drvName = dp.driverName;
        drvInfo = dp.driverInfo;
    }

    VkPhysicalDeviceFeatures feats{};
    if (pfn_getFeats) pfn_getFeats(gpu, &feats);

    std::vector<VkExtensionProperties> exts;
    if (pfn_enumExt) {
        uint32_t extCount = 0;
        if (pfn_enumExt(gpu, nullptr, &extCount, nullptr) == VK_SUCCESS && extCount > 0) {
            exts.resize(extCount);
            if (pfn_enumExt(gpu, nullptr, &extCount, exts.data()) == VK_SUCCESS) {
                exts.resize(extCount);
            } else {
                exts.clear();
            }
        }
    }

    if (pfn_destroy) pfn_destroy(instance, nullptr);

    std::string halPath = findStockVulkanHalPath();
    uint32_t apiMaj = VK_API_VERSION_MAJOR(props.apiVersion);
    uint32_t apiMin = VK_API_VERSION_MINOR(props.apiVersion);
    uint32_t apiPat = VK_API_VERSION_PATCH(props.apiVersion);

    std::ostringstream oss;
    oss << "{";
    oss << "\"deviceName\":\"" << jsonEscape(props.deviceName) << "\",";
    oss << "\"vendorId\":" << props.vendorID << ",";
    oss << "\"deviceId\":" << props.deviceID << ",";
    oss << "\"apiVersion\":\"" << apiMaj << "." << apiMin << "." << apiPat << "\",";
    oss << "\"apiVersionRaw\":" << props.apiVersion << ",";
    oss << "\"driverVersion\":" << props.driverVersion << ",";
    oss << "\"driverName\":\"" << jsonEscape(drvName.c_str()) << "\",";
    oss << "\"driverInfo\":\"" << jsonEscape(drvInfo.c_str()) << "\",";
    oss << "\"stockHalPath\":\"" << jsonEscape(halPath.c_str()) << "\",";

    oss << "\"limits\":{";
    oss << "\"maxImageDimension2D\":" << props.limits.maxImageDimension2D << ",";
    oss << "\"maxPushConstantsSize\":" << props.limits.maxPushConstantsSize << ",";
    oss << "\"maxBoundDescriptorSets\":" << props.limits.maxBoundDescriptorSets << ",";
    oss << "\"maxSamplerAnisotropy\":" << props.limits.maxSamplerAnisotropy << ",";
    oss << "\"maxComputeWorkGroupInvocations\":" << props.limits.maxComputeWorkGroupInvocations;
    oss << "},";

    auto bf = [](VkBool32 v) { return v ? "true" : "false"; };
    oss << "\"features\":{";
    oss << "\"textureCompressionBC\":" << bf(feats.textureCompressionBC) << ",";
    oss << "\"textureCompressionASTC_LDR\":" << bf(feats.textureCompressionASTC_LDR) << ",";
    oss << "\"textureCompressionETC2\":" << bf(feats.textureCompressionETC2) << ",";
    oss << "\"geometryShader\":" << bf(feats.geometryShader) << ",";
    oss << "\"tessellationShader\":" << bf(feats.tessellationShader) << ",";
    oss << "\"logicOp\":" << bf(feats.logicOp) << ",";
    oss << "\"depthClamp\":" << bf(feats.depthClamp) << ",";
    oss << "\"depthBiasClamp\":" << bf(feats.depthBiasClamp) << ",";
    oss << "\"fillModeNonSolid\":" << bf(feats.fillModeNonSolid) << ",";
    oss << "\"wideLines\":" << bf(feats.wideLines) << ",";
    oss << "\"multiDrawIndirect\":" << bf(feats.multiDrawIndirect) << ",";
    oss << "\"drawIndirectFirstInstance\":" << bf(feats.drawIndirectFirstInstance) << ",";
    oss << "\"shaderClipDistance\":" << bf(feats.shaderClipDistance) << ",";
    oss << "\"shaderCullDistance\":" << bf(feats.shaderCullDistance) << ",";
    oss << "\"shaderInt64\":" << bf(feats.shaderInt64) << ",";
    oss << "\"shaderFloat64\":" << bf(feats.shaderFloat64) << ",";
    oss << "\"shaderInt16\":" << bf(feats.shaderInt16) << ",";
    oss << "\"dualSrcBlend\":" << bf(feats.dualSrcBlend) << ",";
    oss << "\"independentBlend\":" << bf(feats.independentBlend) << ",";
    oss << "\"vertexPipelineStoresAndAtomics\":" << bf(feats.vertexPipelineStoresAndAtomics) << ",";
    oss << "\"fragmentStoresAndAtomics\":" << bf(feats.fragmentStoresAndAtomics) << ",";
    oss << "\"robustBufferAccess\":" << bf(feats.robustBufferAccess) << ",";
    oss << "\"samplerAnisotropy\":" << bf(feats.samplerAnisotropy);
    oss << "},";

    oss << "\"extensions\":[";
    for (size_t i = 0; i < exts.size(); ++i) {
        if (i > 0) oss << ",";
        oss << "\"" << jsonEscape(exts[i].extensionName) << "\"";
    }
    oss << "]}";

    return env->NewStringUTF(oss.str().c_str());
}
