# Dot Ruto Bridge 使用手冊

[專案首頁](../README.md) · [下載測試版](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/releases) · [更新日誌](RELEASES.md) · [常見問題](FAQ.md)

| 我想做什麼 | 從這裡開始 |
| --- | --- |
| 安裝或更新 Android App | [選擇檔案與核對版本](#安裝與更新) |
| 第一次連接 ChatGPT | [自行設定私人插件](ANDROID-PRIVATE-PLUGIN.md) 或 [交給 Dot 或 Codex 協助設定](DEPLOY-PRIVATE-PLUGIN.md) |
| 檢查能否安全操作 | [用計算機測試讀圖、點按與停止](ANDROID-PRIVATE-PLUGIN.md#4-用計算機驗收最後停止分享) |
| 再次使用已設定的插件 | [分享與重連](#分享與重連) · [預覽與停止](#預覽與停止) |

## 安裝與更新

> [!IMPORTANT]
> **GitHub 發布的 Beta 1 至 Beta 4 各自使用不同的偵錯簽章。** 套件名稱均為 `com.rosan.ruto.dotbridge`，無法跨簽章覆蓋安裝。解除安裝會清除本機資料。如需保留資料，請保留原安裝，另用測試裝置試用新版。

在 Android 的「應用程式資訊」查看目前版本。[Beta 1](RELEASES.md#beta-1) 顯示為 **Ruto Dot Bridge**（1.9.23），[Beta 2](RELEASES.md#beta-2) 、[Beta 3](RELEASES.md#beta-3) 與 [Beta 4](RELEASES.md#beta-4) 顯示為 **Dot Ruto Bridge**，可用版本名稱的 `beta.2`、`beta.3` 或 `beta.4` 區分。

到 [GitHub Releases](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/releases) 選定版本。初次安裝只需下載 APK。各版均為可偵錯的測試版，請在 Android 8.0 以上的測試裝置使用，避免分享敏感畫面。

| 發布頁檔案 | 用途 |
| --- | --- |
| APK · Debug | 安裝 Android App，檔名以 `-debug.apk` 結尾。 |
| ZIP · Skill | 選用的[私人插件技能範本](DEPLOY-PRIVATE-PLUGIN.md#下載與匯入)，不含憑證或 MCP 連線。 |
| SHA256SUMS.txt | 核對同一版本的 APK 和技能範本。 |
| Source code | GitHub 依版本標籤產生的原始碼，供[自行建置](../README.md#從原始碼建置)。 |

<details>
<summary>如何核對下載的 APK？</summary>

下載同一版的 APK 和 SHA256SUMS.txt，在下載目錄執行對應指令。以下以 Beta 4 為例。

**Windows PowerShell**

```powershell
Get-FileHash .\Dot-Ruto-Bridge-v1.9.23-beta.4-debug.apk -Algorithm SHA256
```

**macOS 或 Linux**

```sh
shasum -a 256 Dot-Ruto-Bridge-v1.9.23-beta.4-debug.apk
```

將結果與 SHA256SUMS.txt 中同名 APK 的校驗值比對，英文字母可忽略大小寫。若不一致，請勿安裝。

</details>

## 第一次使用

1. [啟動 Shizuku](https://shizuku.rikka.app/guide/setup/) 並授權 App。確認首頁顯示「權限服務已連線」。
2. 在「LLM 模型」→「Dot」設定隧道。依[接入指南](ANDROID-PRIVATE-PLUGIN.md)在手機啟動分享，並在 ChatGPT 選取同一條隧道。使用技能範本仍須完成這一步。
3. 重新整理工具，請助理在副螢幕開啟計算機，讀圖後點按一次 7，再讀回結果。確認主螢幕沒有切換，最後停止分享。

## 分享與重連

在「分享設定」選擇本次要分享的副螢幕。只想檢視時，選擇既有副螢幕並關閉「允許操作副螢幕」。需要助理建立臨時螢幕並操作時，選「Dot 可建立與釋放臨時副螢幕」並開啟操作權限。

選擇「連線時效」後按「開始分享」。已有隧道設定時，等待狀態顯示「已連到隧道」。同一次分享中斷線後，先確認分享仍有效，再重連並讀取新畫面，避免重複建立副螢幕。

| 版本 | MCP 隧道何時停止 |
| --- | --- |
| Beta 2、3 · 10 分鐘 | 從開始分享起算，與分享一起到期。重連不會重新計時。 |
| Beta 2、3 · 手動停止前有效 | 沒有額外倒數。離開設定頁後仍在分享，App 結束執行或手機重啟後不會自動恢復。 |
| Beta 1 | 隧道另有 10 分鐘時限，即使手機仍在分享也可能斷線。 |

更新 App 後，若工具或參數有變動，請在隧道連線時[重新整理工具](ANDROID-PRIVATE-PLUGIN.md#3-重新整理工具確認兩邊的權限)。沿用同一條隧道即可保留原插件。

## 預覽與停止

首次取圖後，點分享通知即可在「螢幕控制」查看唯讀預覽。從 Beta 2 起，支援泡泡的 Android 11 以上裝置也能從同一條通知展開泡泡。

**Beta 4** 可在預覽按「我來操作」。接管期間暫停遠端讀寫，收合泡泡也不會交還控制。按「交還給 Dot」後，回到聊天請助理繼續。更新後請在原插件按 **Refresh**，確認求助工具 `request_secondary_handoff` 已出現。[接管與交還](ANDROID-PRIVATE-PLUGIN.md#從分享通知預覽)

**Beta 3** 新增「顯示副螢幕泡泡」。長按桌面上的 App 圖示選取捷徑，或在分享卡按同名按鈕。此操作只會請求展開目前的唯讀預覽，不會開始分享或切換螢幕。若系統未展開，請查看[泡泡設定](FAQ.md#看得到通知卻沒有泡泡按鈕)。

| 操作 | 結果 |
| --- | --- |
| 收合泡泡 | 預覽暫停取圖，分享仍在進行。 |
| 停止 MCP 隧道 | 中斷 MCP 連線，本機分享仍可繼續。 |
| 釋放臨時副螢幕 | 回收本次管理的臨時螢幕，分享可能仍在進行。 |
| **停止分享** | 中斷隧道、撤銷憑據、關閉預覽並回收本次建立的臨時螢幕。手動選取的螢幕會保留。 |

要結束本次授權，請在 App 或分享通知按「停止分享」，確認插件已無法讀取新畫面。若仍看到副螢幕，請查看[回收與預覽問題](FAQ.md#副螢幕與預覽)。
