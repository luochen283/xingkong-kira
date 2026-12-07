# 第三方声明

## FSRS-6 调度器（`src/main/kotlin/dev/planetarium/sky/plugin/vocab/fsrs/`）

对以下 MIT 许可项目算法的 Kotlin 重新实现，并以 py-fsrs 生成的向量做一致性验证（`src/test/resources/fsrs_conformance_fsrs6.json`）：

- open-spaced-repetition/py-fsrs — Copyright (c) 2022 Open Spaced Repetition — MIT License
- open-spaced-repetition/ts-fsrs — Copyright (c) 2022 Open Spaced Repetition — MIT License

MIT License

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

本插件不包含上述项目的源代码副本；未使用 GPL 许可的 FsrsKt 与无许可文件的 FSRS-Kotlin。

## Zstandard 解码器与 XXH64（`.../compat/ZstdDecoder.kt`）

依据公开规范 RFC 8878（Zstandard Compression and the 'application/zstd' Media Type）与 xxHash 算法说明从零实现，
只含解压、不含字典，不包含任何上游源码：

- Zstandard 参考实现 facebook/zstd（BSD-3-Clause / GPLv2 双许可）——未复制，仅作为规范补充阅读；其 libzstd 经 python
  `zstandard` 0.25 用于生成测试向量（`src/test/resources/fixtures/zstd/`），不进入产品代码。
- 曾评估的纯 Kotlin 库 meshtastic/kzstd（GPL-3.0）——许可与本插件不兼容，且插件禁止第三方依赖，未采用。
- xxHash（Cyan4973/xxHash，BSD-2-Clause）——只实现了 XXH64 算法，用于 zstd 帧的内容校验。

## 只读 SQLite 文件解析器（`.../compat/SqliteReader.kt`）

依据 SQLite 公开文件格式文档（https://www.sqlite.org/fileformat2.html，公有领域）从零实现，不包含 SQLite 源码。

## Protocol Buffers 线格式读取器（`.../util/ProtoReader.kt`）

依据 protobuf 公开编码规范实现，不依赖 protobuf 运行时。
