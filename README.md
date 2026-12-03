# KLEE Driver Injector

App Android isolado e focado em **injeção de drivers Vulkan customizados** (`.zip` / `.adpkg.zip` — **PanVK**, **Turnip**, **AdrenoTools**) em aplicativos e jogos Android `arm64-v8a`, **sem Zygisk e sem reiniciar**.

## Principais Recursos

- **Modo Híbrido (Root + Sem Root)**:
  - **Modo Root (KernelSU / Magisk / APatch)**: backup automático dos APKs originais, injeção em 1 toque, troca instantânea de driver ao abrir o app (sem reinstalar), ativação automática de **ANGLE** (`OpenGL ES → Vulkan`), verificação ao vivo via `/proc/<pid>/maps` + `boot_trace.txt` e restauração 1-toque do APK original.
  - **Modo Sem Root (Universal)**: importa e testa drivers `.zip` nativamente sem Root, embute o driver escolhido + `libadrenotools` direto dentro do APK (inclusive split APKs), salva em `Download/KLEE-Driver-Injector/` e instala via `PackageInstaller` nativo do Android (com botão para copiar comando ADB de ANGLE).
- **Motor Nativo Android 10–16 (`:vkbridge` + `:vkbootstrap` + `:vkpatcher`)**:
  - Usa `libadrenotools` + `linkernsbypass` + **ELF64 GOT hooking determinístico** (`SHN_UNDEF` + `libnativeloader.so` / `libEGL.so` / `*angle*.so`) — sem dependência de ByteHook/ShadowHook/Zygisk e 100% compatível com Android 16 (SDK 36) e páginas de 16 KB.
- **Testador Nativo de Drivers (`AdrenoToolsProbe`)**:
  - Testa qualquer `.zip` PanVK/Turnip dentro do próprio app (sem Root), exibindo GPU detectada, versão da API Vulkan, nome do driver Mesa e contagem de extensões.
- **Detector de API Gráfica & Anti-Tamper**:
  - Identifica automaticamente **Vulkan Nativo**, **OpenGL ES** (nativo `.so` ou Java `GLSurfaceView` via `classes.dex`) ou **Híbrido**, orientando quando ativar **ANGLE**.
  - Detecta proteções **Anti-Tamper** (`libpairipcore.so` / Google Play Pairip, Promon SHIELD / Supercell, Tencent/ACE Anti-Cheat) e alerta antes de re-assinar o APK.

## Módulos

- `:app` — Interface Jetpack Compose Material 3 (Apps, Drivers, Logs) + orquestrador Híbrido Root / Sem Root.
- `:vkbridge` — Biblioteca nativa C++20 (`libklee_vk_bridge.so` + `libadrenotools` + `linkernsbypass` + `plt_hook.cpp`).
- `:vkbootstrap` — `KleeVulkanAppComponentFactory` (compilado em `bootstrap.dex` com suporte a config dinâmico Root e extração de driver embutido Sem Root).
- `:vkpatcher` — Patcher de `AndroidManifest.xml` (`ARSCLib 1.3.5`), empacotamento com alinhamento 16 KB e assinatura `v1+v2+v3` (`apksig 8.7.3`).

## Build

```bash
gradle --no-daemon assembleDebug
```
