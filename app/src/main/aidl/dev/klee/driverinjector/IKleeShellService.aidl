package dev.klee.driverinjector;

interface IKleeShellService {
    void destroy() = 16777114;
    String runCommand(String command) = 1;
    int getUid() = 2;
}
