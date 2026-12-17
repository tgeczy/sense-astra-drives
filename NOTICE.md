# Credits and third-party software

Astra Drives is an independent project for BrailleSense owners. HIMS and Selvas do not publish or support it. The [MIT license](LICENSE) applies to the original Astra Drives work. Other people's code and data retain their respective licenses.

## BrailleSense SDK

Unofficial BrailleSense SDK by [emassey0135](https://github.com/emassey0135). Licensed under the [Apache License, Version 2.0](https://github.com/emassey0135/braillesense-sdk/blob/6b4b028bbd494919d5f20e2f4243017de4ffc6cc/LICENSE). See the [SDK's NOTICE](https://github.com/emassey0135/braillesense-sdk/blob/6b4b028bbd494919d5f20e2f4243017de4ffc6cc/NOTICE).

The submodule refers to the upstream repository maintained by emassey0135. The patch in `sdk/bs6.patch` includes SDK context and carries local changes to the settings provider, translation setup, key logging, and secret text entry. Those changes apply to a generated copy of the SDK for this app. Treat that patched SDK as Apache-2.0. The upstream project and this project are maintained separately.

The optional [Switchboard](https://github.com/emassey0135/switchboard) build reads its SDK's arm64 JNI library and braille tables from a user-supplied APK. It does not bundle the Switchboard application.

## Build inputs

- [liblouis](https://github.com/liblouis/liblouis/releases/tag/v3.40.0) is a separate native shared library under LGPL-2.1-or-later. See the [matching release source](https://github.com/liblouis/liblouis/releases/download/v3.40.0/liblouis-3.40.0.tar.gz). Each braille table has its own licensing information. The build also accepts another source tree, so keep track of your chosen revision.
- [Codelibs jCIFS 3.0.6](https://github.com/codelibs/jcifs) is the SMB client, LGPL-2.1. [Matching Maven sources](https://repo.maven.apache.org/maven2/org/codelibs/jcifs/3.0.6/jcifs-3.0.6-sources.jar). The small `SingleEntry.java` adapter in this repository lives in its package to access package-private operations.
- [SLF4J API and NOP 1.7.36](https://www.slf4j.org/license.html) provide the logging facade and its no-output implementation, MIT.
- [Bouncy Castle bcprov-jdk18on 1.85](https://www.bouncycastle.org/about/bouncy-castle-licence/) provides cryptographic primitives under the Bouncy Castle license.
- [Kotlin](https://github.com/JetBrains/kotlin) supplies the language runtime, Apache-2.0. Android build tools and Gradle have their own terms.

This repository publishes source and build instructions. If you distribute a binary, review the licenses for the exact components you used. Preserve applicable notices and meet the corresponding source and replacement requirements for LGPL libraries. In particular, a compact build can use a different liblouis version from the standalone default.
