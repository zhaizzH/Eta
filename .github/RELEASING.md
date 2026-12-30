# Eta 一加 7 Pro / Android 10 移植版发布流程

本仓库 `zhaizzH/Eta` 是上游 [Mangi-11/Eta](https://github.com/Mangi-11/Eta) 的非官方移植分支。
发布流程：通过 `v*` 标签触发 `.github/workflows/android-release.yml` 构建、校验并**直接发布**
Release，无需人工确认；App 内更新检查读取本仓库的 `releases/latest`。

## 配置签名 Secrets

发布证书和密码不得提交到 Git。首次使用前，在 **本仓库** 的
`Settings > Secrets and variables > Actions` 中添加：

- `ETA_RELEASE_KEYSTORE_BASE64`：发布证书的 Base64 文本
- `ETA_RELEASE_STORE_PASSWORD`：KeyStore 密码
- `ETA_RELEASE_KEY_ALIAS`：Key alias
- `ETA_RELEASE_KEY_PASSWORD`：Key 密码

如果还没有自己的发布证书，可以用 JDK 的 `keytool` 生成一个（示例，参数按需修改）：

```bash
keytool -genkeypair -v -keystore Eta-port-release.jks -alias eta-port \
  -keyalg RSA -keysize 2048 -validity 10000
```

Windows PowerShell 可以把证书转成 Base64：

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes(".\\Eta-port-release.jks")) | Set-Clipboard
```

macOS / Linux：

```bash
base64 < /path/to/Eta-port-release.jks | tr -d '\n' | pbcopy
```

也可以使用 GitHub CLI（密码类 Secret 不要直接写在命令参数中，运行后按提示输入）：

```bash
base64 < /path/to/Eta-port-release.jks | gh secret set ETA_RELEASE_KEYSTORE_BASE64 --repo zhaizzH/Eta
gh secret set ETA_RELEASE_STORE_PASSWORD --repo zhaizzH/Eta
gh secret set ETA_RELEASE_KEY_ALIAS --repo zhaizzH/Eta
gh secret set ETA_RELEASE_KEY_PASSWORD --repo zhaizzH/Eta
```

注意：本仓库使用自己的发布证书，签名与上游官方 APK 不同；从上游官方版切换过来时需要先卸载
（卸载前自行备份数据），之后本仓库各版本之间可以直接覆盖升级。

## 同步上游并发布新版本

1. 拉取并合并上游：

   ```bash
   git fetch upstream
   git merge upstream/main
   ```

   解决冲突、在真机（一加 7 Pro / Android 10 / 氢OS 10）上验证通过后提交。

2. 更新根目录 `version.properties` 中的 `versionCode` 与 `versionName`：
   - `versionCode` 规则为 `yyyyMMdd` + 两位当日序号（01 起），只能递增；
   - `versionName` 必须保持三段点分数字（部分协议会把版本号作为 `client_version` 上报），
     在本仓库已发布版本之后递增（当前已发布 `4.0.4`，下一次发版为 `4.0.5`）。

3. 提交版本号改动并推送 `main`：

   ```bash
   git add version.properties
   git commit -m "port(release): 准备发布 4.0.4"
   git push origin main
   ```

4. 创建并推送与 `versionName` 一致的标签（标签必须等于 `v<versionName>`，否则工作流会失败并
   拒绝创建 Release）：

   ```bash
   git tag v4.0.4
   git push origin v4.0.4
   ```

5. 等待 `Eta Build` 工作流完成：Lint、单元测试与 APK 构建全部通过后，工作流会自动创建并直接
   发布附带 `Eta-v4.0.4.apk` 的 Release（标题带移植版标识，并标记为 latest）。发布完成后 App 内
   「检查更新」即可读取到该版本；可在仓库 `Releases` 页面确认附件与自动生成的变更说明。

## 构建与检查

以下情况会在同一次工作流中生成 Debug APK 和经过签名验证的 Release APK，
并作为两个可直接下载的 Actions Artifact 保存 14 天：

- 向 `main` 推送提交（仅改文档、`LICENSE` 或单独更新 `version.properties` 时不触发）
- 推送 `v*` 标签
- 在 GitHub 的 `Actions > Eta Build` 中手动运行

推送 `v*` 标签时，工作流还会并行执行 Lint 与单元测试。检查失败不影响 APK 上传，但会阻止
自动发布 Release。

非标签构建会在版本名后追加 SemVer 构建元数据 `+<短提交号>`，例如 `Eta-v4.0.4+a1b2c3d.apk`，
用于区分同一版本号下的不同构建；只有标签构建产出不带后缀的正式版本名。Actions Artifact
需要登录才能下载且到期失效，仅供开发测试，面向用户的分发只使用 GitHub Releases。

正式发布前先更新根目录 `version.properties` 中的 `versionCode` 和 `versionName`
（单独提交该文件不会触发 `main` 分支构建），然后创建与 `versionName` 对应的标签。
`versionCode` 使用 `yyyyMMdd` 加两位当日序号，只能递增，否则已安装用户无法覆盖升级。
推送标签时，工作流会校验标签与 `versionName` 一致，不一致时构建失败。例如发布 `4.0.4`：

```bash
git tag v4.0.4
git push origin v4.0.4
```

标签构建完成后，工作流会直接创建并发布附带 `Eta-v4.0.4.apk` 的 Release
（标题带移植版标识，并标记为 latest），无需人工确认；App 内更新检查即可从
`releases/latest` 读取到该版本。
