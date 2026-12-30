# TetherGuard 0.1.0-beta.4 | Third-party notices

The [MIT license](LICENSE) covers Nikhil Kumar's original TetherGuard code and eligible documentation. Other authors retain their rights. Keep this information, the notice files and the corresponding source materials with the distribution.

## Windows tray library and source access

**The Windows companion uses pystray 0.19.5. The library and its use are covered by the GNU Lesser General Public License, version 3 or later.** Copyright © 2016–2022 Moses Palmér and © 2022 Stephan Helma. File-specific credits are preserved. You may modify the library and recombine TetherGuard with it. TetherGuard imposes no restriction on debugging such modifications, including reverse engineering for that purpose.

The [TetherGuard Windows sources](windows/) include the build scripts and assets. The private candidate supplies [pystray v0.19.5](https://github.com/moses-palmer/pystray/tree/1907f8681d6d421517c63d94f425f9cdd74d0034), [GPLv3](https://opensource.org/license/gpl-3-0), [LGPLv3](https://opensource.org/license/lgpl-3-0), and a guide for building a modified copy. Keep the source and notices available alongside any corresponding Windows binaries.

## Android

TetherGuard uses AndroidX, Jetpack Compose, Material 3, Kotlin and kotlinx libraries, JetBrains annotations, JSpecify, javax.inject, Guava ListenableFuture, DataTransport, Firebase components and encoders, Google Play services, ODML and ML Kit. The Android Open Source Project, JetBrains, Google and the respective authors retain their copyrights. The distribution includes an Android component index for all 128 release graph entries, with separate evidence categories for cached declarations, project terms and public metadata. [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0) covers the principal AndroidX and Kotlin libraries.

The Android SDK terms apply to Play services base, basement, tasks and ODML image as recorded by the POMs. Google Code Scanner, ML Kit common, barcode-scanning-common and vision-common refer to the [ML Kit terms](https://developers.google.com/ml-kit/terms). See also the [Android SDK agreement](https://developer.android.com/studio/terms) and [privacy notice](PRIVACY.md). Dependency names alone do not establish which APIs the app calls.

## Windows components

The portable archive contains notices under `TetherGuard/ThirdPartyNotices/` and runtime-specific files in the application and pairing folders. The distribution supplies supplemental notices for the Python runtime and native components.

| Component | License information |
| --- | --- |
| Python 3.14.6, Tcl and Tk 8.6.15 | PSF license and historical terms, Tcl/Tk license terms |
| QR generator by Kazuhiko Arase, 2012 | [MIT license](windows/windows/LICENSE-QR.txt) |
| Pillow 12.3.0, NumPy 2.5.1 | MIT-CMU and BSD-family terms with bundled codec, math and vendor notices. NumPy includes OpenBLAS, LAPACK and GCC runtime exception information. |
| psutil 7.2.2, charset-normalizer 3.4.9, PyYAML 6.0.3, LibYAML 0.2.5, six 1.17.0 | BSD-3-Clause for psutil, MIT for the other four |
| pywin32 312 | Project and component terms. The archive identifies pywintypes and win32pdh. Package-wide license metadata can also describe other modules. |
| OpenSSL 3.5, libffi 3.4.8, Expat 2.8.2, libmpdec 4.0.1 | Apache 2.0, MIT, MIT and BSD-2-Clause, respectively |
| bzip2 1.0.8, liblzma from XZ 5.8.2, zlib 1.3.2, Zstandard 1.5.7 | bzip2 terms, 0BSD for the liblzma runtime, zlib and Zstandard BSD terms |
| Microsoft UCRT and Visual C++ runtime files | Microsoft terms apply to these files. See [UCRT deployment](https://learn.microsoft.com/en-us/cpp/windows/universal-crt-deployment) and [Visual C++ redistribution](https://learn.microsoft.com/en-us/cpp/windows/redistributing-visual-cpp-files). |
| PyInstaller 6.22.3, hooks, pywin32-ctypes and packaging tools | The builder records versions and copies available tool notices. PyInstaller supplies a bootloader exception. Its [license](https://pyinstaller.org/en/stable/license.html) leaves dependency obligations in place. |

These are the principal components identified during the private beta review. Platform terms, component-specific notices and any included exceptions remain applicable.
