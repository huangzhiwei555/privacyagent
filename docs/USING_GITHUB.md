# 上传到 GitHub

当前仓库已经上传：

- 仓库：https://github.com/huangzhiwei555/privacyagent （Public，`main` 分支）
- Release：https://github.com/huangzhiwei555/privacyagent/releases/tag/v0.1.0
- 本地 remote：`origin` 已指向上述仓库

之后的日常提交流程：

```powershell
cd "C:\Users\huangzhiwei\Documents\deepseek-harness\default-workspace\materials\src\app\PrivacyAgent"
git add -A
git commit -m "your message"
git push
```

（若本机 push 弹登录窗口，用 Git Credential Manager / 浏览器授权即可。）

## 会被上传 / 不会被上传

`.gitignore` 已排除：

- `app/build/`、`.gradle/`、`*.apk`、`local.properties`
- `*.gguf`、`*.onnx`、`*.nb`、`.part`、`app/src/main/jniLibs/`
- `bench/results/`、`*.log`、`bench/tests/_work/`

所以 GitHub 上不会有 378 MB 的 GGUF、APK、SDK 或本机路径。
`models_download_manifest.json` 只记录权重的大小与 SHA-256（路径已改为相对路径）。

## 方法 A：网页建仓 + 命令行推送（推荐）

1. 打开 https://github.com/new
2. Repository name 填 `privacyagent`，选 **Private**，不要勾 README / .gitignore / license。
3. 在该仓库页面复制 HTTPS 地址，例如 `https://github.com/<你的用户名>/privacyagent.git`。
4. 在本机 PowerShell 执行：

```powershell
cd "C:\Users\huangzhiwei\Documents\deepseek-harness\default-workspace\materials\src\app\PrivacyAgent"

git remote add origin https://github.com/<你的用户名>/privacyagent.git
git branch -M main
git push -u origin main
```

第一次 push 会弹出登录窗口（Git Credential Manager / 浏览器授权）。
如果弹不出来，可以用 Personal Access Token 作为密码，或先装 GitHub CLI。

## 方法 B：GitHub CLI 一步建仓

```powershell
winget install --id GitHub.cli
gh auth login          # 选 GitHub.com -> HTTPS -> 浏览器登录
cd "C:\Users\huangzhiwei\Documents\deepseek-harness\default-workspace\materials\src\app\PrivacyAgent"
gh repo create privacyagent --private --source . --remote origin --push
```

## 如果你要我来推

我需要两样东西之一：

- 已建好的仓库 URL，且你已在本机完成 `git push` 的登录授权（我执行 `git remote add` + `git push`）；
- 或先装好 `gh` 并执行 `gh auth login`，之后我可以运行 `gh repo create ... --push`。

因为需要你的账号，我不能替你注册或登录 GitHub。

## 上传前请确认

1. **代码来源授权**：这套代码来自熊沂冰的毕设，先把仓库设为 Private；
   要公开前，确认本人/学校/导师对代码与论文材料的授权。
2. **不要上传权重**：`fetch_models.py` 可从 ModelScope 重新下载。
3. **不要上传 `local.properties`、API Key、日志**：已在 `.gitignore` 中。
4. 仓库内没有 `LICENSE` 文件；如需开源，先决定许可证（例如 MIT/Apache-2.0）。
