# Eta 一加 7 Pro / Android 10 移植版发布流程

本仓库 `zhaizzH/Eta` 是上游 [Mangi-11/Eta](https://github.com/Mangi-11/Eta) 的非官方移植分支。
发布流程与上游相同：通过 `v*` 标签触发 `.github/workflows/android-release.yml` 构建并生成
Release 草稿，App 内更新检查读取本仓库的 `releases/latest`。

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

2. 递增 `app/build.gradle.kts` 中的 `versionCode` 与 `versionName`：
   - `versionCode` 规则为 `yyyyMMdd` + 两位当日序号（01 起），只能递增；
   - `versionName` 必须保持三段点分数字（部分协议会把版本号作为 `client_version` 上报），
     在上游版本之后递增：上游 `4.0.2` 之后本分支首发 `4.0.3`，后续依次递增为 `4.0.4`。

3. 提交版本号改动并推送 `main`：

   ```bash
   git commit -am "port(release): 准备发布 4.0.3"
   git push origin main
   ```

4. 创建并推送与 `versionName` 一致的标签（标签必须等于 `v<versionName>`，否则工作流会失败并
   拒绝创建 Release）：

   ```bash
   git tag v4.0.3
   git push origin v4.0.3
   ```

5. 等待 `Eta Build` 工作流完成，然后：
   1. 在仓库的 `Releases` 中打开 `v4.0.3` 草稿，确认附件为 `Eta-v4.0.3.apk`；
   2. 改写发布说明（注明基于的上游版本与本次移植改动）；
   3. 检查版本、说明和附件后手动发布。发布后 App 内「检查更新」即可读取到该版本。

## 构建与检查

以下情况会在同一次工作流中生成 Debug APK 和经过签名验证的 Release APK，
并作为两个可直接下载的 Actions Artifact 保存 14 天：

- 向 `main` 推送提交
- 推送 `v*` 标签
- 在 GitHub 的 `Actions > Eta Build` 中手动运行

同一工作流会并行执行 Lint 与单元测试。检查失败不影响 APK 上传，但推送标签时不会创建
Release 草稿。非标签构建会在版本名后追加构建元数据 `+<短提交号>`；只有标签构建产出不带
后缀的正式版本名。
