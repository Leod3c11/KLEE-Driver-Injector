// SPDX-License-Identifier: BSD-2-Clause
// Copyright © 2021 Billy Laws

#include <initializer_list>
#include <cstdint>
#include <errno.h>
#include <sys/stat.h>
#include <sys/mman.h>
#include <fcntl.h>
#include <unistd.h>
#include <link.h>
#include <elf.h>
#include "elf_soname_patcher.h"

bool elf_soname_patch(const char *libPath, int targetFd, const char *sonamePatch) {
    struct stat libStat{};
    if (stat(libPath, &libStat) || libStat.st_size <= 0)
        return false;

    if (ftruncate(targetFd, libStat.st_size) == -1)
        return false;

    // Map the memory so we can read our elf into it
    auto mappedLib{reinterpret_cast<uint8_t *>(mmap(nullptr, libStat.st_size, PROT_READ | PROT_WRITE, MAP_SHARED, targetFd, 0))};
    if (mappedLib == MAP_FAILED)
        return false;

    int libFd{open(libPath, O_RDONLY)};
    if (libFd < 0) {
        munmap(mappedLib, libStat.st_size);
        return false;
    }

    // Read full lib elf into target file (loop to handle partial reads on large drivers)
    ssize_t totalRead = 0;
    while (totalRead < libStat.st_size) {
        ssize_t n = read(libFd, mappedLib + totalRead, static_cast<size_t>(libStat.st_size - totalRead));
        if (n < 0) {
            if (errno == EINTR) continue;
            close(libFd);
            munmap(mappedLib, libStat.st_size);
            return false;
        }
        if (n == 0) break;
        totalRead += n;
    }

    close(libFd);
    if (totalRead != libStat.st_size) {
        munmap(mappedLib, libStat.st_size);
        return false;
    }

    auto eHdr{reinterpret_cast<ElfW(Ehdr) *>(mappedLib)};
    if (eHdr->e_shoff != 0 && eHdr->e_shnum > 0 &&
        eHdr->e_shoff + static_cast<uint64_t>(eHdr->e_shnum) * sizeof(ElfW(Shdr)) <= static_cast<uint64_t>(libStat.st_size)) {
        auto sHdrEntries{reinterpret_cast<ElfW(Shdr) *>(mappedLib + eHdr->e_shoff)};

        // Iterate over section headers to find the .dynamic section
        for (ElfW(Half) i{}; i < eHdr->e_shnum; i++) {
            auto &sHdr{sHdrEntries[i]};
            if (sHdr.sh_type == SHT_DYNAMIC && sHdr.sh_link < eHdr->e_shnum && sHdr.sh_entsize > 0) {
                auto strTab{reinterpret_cast<char *>(mappedLib + sHdrEntries[sHdr.sh_link].sh_offset)};
                auto dynHdrEntries{reinterpret_cast<ElfW(Dyn) *>(mappedLib + sHdr.sh_offset)};

                // Iterate over .dynamic entries to find DT_SONAME
                for (ElfW(Xword) k{}; k < (sHdr.sh_size / sHdr.sh_entsize); k++) {
                    auto &dynHdrEntry{dynHdrEntries[k]};
                    if (dynHdrEntry.d_tag == DT_SONAME) {
                        char *soname{strTab + dynHdrEntry.d_un.d_val};

                        // Partially replace the old soname with the soname patch
                        size_t charIdx{};
                        for (; soname[charIdx] != 0 && sonamePatch[charIdx] != 0; charIdx++)
                            soname[charIdx] = sonamePatch[charIdx];

                        break;
                    }
                }
                break;
            }
        }
    }

    munmap(mappedLib, libStat.st_size);
    return true;
}
