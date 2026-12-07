# 0.8.0 发布构建与检查

> 先前已构建的 0.8.0 未签名 APK 基于 `62f7635`；之后源码有桥接收尾修改。该旧 APK 不包含后续源码修改，也不能作为后续源码已重新构建或验收的证据。当前交接包不含 APK，见 `docs/HANDOFF.md`。

- 应用 ID `dev.planetarium.sky`，versionName `0.8.0`，versionCode `13`。Release 开启代码和资源压缩；M1/M5 诊断入口和 sample 插件仅保留在 Debug 构建。测试源码继续保留用于回归。
- `./gradlew :app:verifyReleaseDistribution` 先执行 assembleRelease，再用 `scripts/verify-release-apk.py` 检查指定版本、已知测试标记和未签名状态。需要 JDK、Python 3、Android SDK build-tools，设置 `ANDROID_SDK_ROOT` 或 `ANDROID_HOME`。脚本有 Python 单元测试 `python3 -m unittest discover -s scripts/tests -v`。
- 如需构建已签名版本，使用仓库外的 `PLANETARIUM_SIGNING_PROPS` 指向签名配置，或者使用 `~/.planetarium-signing/signing.properties`。配置字段为 `storeFile`（仓库外密钥库的绝对路径）、`storePassword`、`keyAlias`、`keyPassword`，可选 `signingProfile`。密钥和密码不得提交到仓库或发送给他人。运行 `./gradlew :app:verifyReleaseDistribution -PreleaseSignedCheck=true` 要求签名有效，但不会证明它与已安装应用的证书相同。
- 若离线签名现成的未签名 APK：使用 Android SDK `apksigner sign` 和密钥持有人安全保管的原正式密钥，签名后用 `apksigner verify --verbose --print-certs` 验证，并与设备上旧版本的证书指纹比较。签名后运行 `python3 scripts/verify-release-apk.py <signed.apk> --expect-signed`。密钥密码不要写进命令行或共享日志。APK 签名后不要再修改其内容。
- 保留与实际发布 APK 对应的 R8 `mapping.txt`，用于符号化崩溃日志；不要把它误认为测试内容。仅供维护者保管。
- 静态门禁只查已知标记，不是穷尽性证明，也不能代替设备验证。签名、视觉、连接、旧版覆盖升级及数据迁移需分别验证。0.8.0 不会自动导入旧变量数据；不要卸载旧应用或清除数据。
