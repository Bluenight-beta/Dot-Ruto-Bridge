# 用 Dot 或 Codex 部署私人插件

[專案首頁](../README.md) · [使用手冊](README.md) · [更新日誌](RELEASES.md) · [常見問題](FAQ.md)

將這頁交給具備插件管理功能的 Dot 或 Codex，讓助理為你的 Ruto 連線設定私人插件。`secondary-screen` 技能說明何時讀圖、如何核對操作結果，以及何時應該停手。MCP 工具由手機提供。

- **已有 Ruto 私人插件**　用 `@` 在對話中選取插件，再貼上下方指令。
- **首次使用**　先依[接入指南第 1 步](ANDROID-PRIVATE-PLUGIN.md#1-在-android-啟動分享核對連線端點)設定手機和隧道。本版的 MCP 端點由隧道識別。手機端填入自己的 Tunnel ID 和 Runtime API key，並選擇分享範圍。在 ChatGPT 選取同一條隧道或填入相同的 Tunnel ID，於平台連線表單完成授權。執行金鑰只填在手機上。

## 可直接交給助理的部署指令

```text
請依這份指南在我目前的帳戶或工作區部署 Dot Ruto Bridge 私人插件。
https://github.com/Bluenight-beta/Dot-Ruto-Bridge/blob/main/docs/DEPLOY-PRIVATE-PLUGIN.md

先檢查我選取的插件。若已連接 Ruto，保留原有連線、權限與其他技能，
合併範本的 secondary-screen 技能與關鍵字。內容相同就不必更新。
若尚無插件，使用我在平台選定的 Ruto 隧道建立一個私人插件。
找不到指定連線、缺少編輯權或無法辨識目標時，列出尚缺的設定並停下。
不要另建伺服器、公開分享、索取金鑰或在部署時操作手機。
完成後回報插件連結、版本、技能檢查結果，以及哪些工具仍待連線驗證。
```

## 下載與匯入

在 [GitHub Releases](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/releases) 選擇檔名以 `-private-plugin-skill-template.zip` 結尾的**私人插件技能範本**，將 ZIP 和上方指令交給助理。若要同步最新技能，請用下表的目前版本，並以連線實際提供的工具為準。若需對照特定 APK，請選擇與 APK 相同的版本標籤。APK 供 Android 安裝，GitHub 自動產生的 Source code 包含完整專案。

| 檔案 | 用途 |
| --- | --- |
| [plugin.json](dot-ruto-bridge/plugin.json) | 新插件的名稱、說明與圖示設定。範本版本獨立於 Android 版本。 |
| [目前的 SKILL.md](dot-ruto-bridge/skills/secondary-screen/SKILL.md) · [Beta 2](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/blob/v1.9.23-beta.2/docs/dot-ruto-bridge/skills/secondary-screen/SKILL.md) · [Beta 1](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/blob/v1.9.23-beta.1/docs/dot-ruto-bridge/skills/secondary-screen/SKILL.md) | 讓助理依照手機當次授權，選擇工具、驗證畫面、處理重連及回收。 |
| [assets/dot.svg](dot-ruto-bridge/assets/dot.svg) | 與 Android 端 Dot 捷徑一致的圖示。 |

範本不含 `mcp.json`、帳戶綁定或隧道設定。支援匯入插件的環境可直接載入 ZIP 取得技能，仍需接上自己的 Ruto MCP 工具。已有插件時，僅合併技能與關鍵字，避免建立第二個插件。請勿將綁定後的私人副本上傳至公開儲存庫。

## 部署流程

### 更新已連接 Ruto 的插件

1. 用使用者選取的插件或其管理連結核對身分、擁有者、可見性和目前版本。若有多個同名插件，先請使用者選取。已有連線就沿用，避免重複建立。
2. 讀取現有清單和技能。若插件由 App 管理，保留 App 綁定、MCP 設定、介面、預設提示及權限。合併 `skills/secondary-screen/SKILL.md` 和 `plugin.json` 的 `keywords`，保留原有的關鍵字、自訂限制與其他技能。不要用範本清單覆蓋已綁定的插件。
3. 有實質變更才依目前版本遞增版號。用讀取時的版本作為更新條件，將變更存回原插件。若版本已變動，重新比對。更新後讀回技能，確認連線和可見性未變。

### 首次建立私人插件

1. 在私人工作目錄準備 `dot-ruto-bridge/`。保留範本中的清單、技能、圖示與 [LICENSE](../LICENSE)。不要將整個 Android 專案打包。
2. 選取使用者在平台確認的現有 Ruto 隧道，保留現有驗證方式。若建立工具支援 OpenAI 的 Tunnel 擴充格式，在私人副本的 `mcp.json` 中設定遠端伺服器，將平台提供的隧道識別碼填入該伺服器的 `extensions.com.openai.tunnelId`，並省略 `url`。不要填入本機除錯位址、分享 Token 或手機的 Runtime API key。
3. 完成綁定後，檢查封裝檔案及連線設定，將插件儲存為私人插件。儲存結果不明時先查詢現有插件，不重複建立。

若助理無法選取隧道或建立工具不支援此格式，請使用者依[手動接入指南](ANDROID-PRIVATE-PLUGIN.md#2-在-chatgpt-建立私人插件)在 ChatGPT 選擇 **Tunnel**，建立私人插件，再回到上面的更新流程。若環境沒有插件編輯功能，保留範本並回報尚未部署。

## 驗收

| 階段 | 通過條件 |
| --- | --- |
| 保存插件 | 能開啟私人插件連結，讀回預期的版本與 `secondary-screen` 技能。 |
| 工具連線 | 手機開始分享後，在 ChatGPT 的插件頁按 **Refresh**。核對 `observe_secondary_screen` 等實際工具、參數及讀寫標記。 |
| 手機操作 | 使用者另外授權測試後，依[計算機驗收步驟](ANDROID-PRIVATE-PLUGIN.md#4-用計算機驗收最後停止分享)完成建屏、讀圖、點按和停止分享。確認停止後取不到新畫面。 |

請分別回報三個階段的結果。手機未分享時，仍可確認技能是否已保存。Android 端新增工具或修改 schema 後，重新連線並刷新原插件即可。只有需要改變助理的操作方式時才更新技能。
