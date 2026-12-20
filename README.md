<p align="center">
  <img src="docs/dot-ruto-bridge/assets/dot.svg" alt="Dot Ruto Bridge" width="96" height="96">
</p>

<h1 align="center">Dot Ruto Bridge</h1>

<p align="center">
  <strong>透過 MCP，讓 AI 助理在獨立的 Android 副螢幕上執行任務。</strong>
</p>

<p align="center">
  <a href="https://github.com/Bluenight-beta/Dot-Ruto-Bridge/releases"><img alt="GitHub 預發布版" src="https://img.shields.io/github/v/release/Bluenight-beta/Dot-Ruto-Bridge?include_prereleases&amp;style=flat-square&amp;label=beta"></a>
  <a href="docs/README.md#安裝與更新"><img alt="Android 8.0 以上" src="https://img.shields.io/badge/Android-8.0%2B-168039?style=flat-square&amp;logo=android&amp;logoColor=white"></a>
  <a href="LICENSE"><img alt="Apache License 2.0" src="https://img.shields.io/badge/License-Apache%202.0-526477?style=flat-square"></a>
</p>

<p align="center">
  <a href="https://github.com/Bluenight-beta/Dot-Ruto-Bridge/releases">下載</a> ·
  <a href="docs/README.md">使用手冊</a> ·
  <a href="docs/RELEASES.md">更新日誌</a> ·
  <a href="docs/FAQ.md">常見問題</a> ·
  <a href="#從原始碼建置">自行建置</a>
</p>

**Dot Ruto Bridge** 是基於 [Ruto-GLM](https://github.com/iamr0s/Ruto-GLM) 開發的 Android 自動化工具。它將 Ruto 的虛擬螢幕、應用程式啟動和觸控操作整合為 [Model Context Protocol（MCP）](https://modelcontextprotocol.io/) 工具，供 ChatGPT 私人插件呼叫。

你可以把一個 App 放在副螢幕上交給助理操作，繼續在主螢幕上使用手機。透過分享通知，隨時都能查看副螢幕或結束分享。

## 核心功能

- **副螢幕管理**　分享現有的副螢幕，或授權 Ruto 為這次任務建立臨時螢幕。Ruto 會等到畫面可讀才回報就緒，重連時優先沿用同一塊螢幕。
- **按需讀取**　只需辨識文字或按鈕時，可以單獨讀取無障礙節點。需要視覺資訊時，才擷取單張畫面或高解析度細節。
- **操作驗證**　開放操作權限後，助理可以啟動 App、點按、滑動、輸入文字和導覽。每次輸入都需要當前畫面的一次性憑據，Android 端會再次核對分享狀態與操作目標。
- **人工接管**　助理可以透過原分享通知請你接手。按「我來操作」後即可在同一塊副螢幕上觸控。遠端讀取與操作暫停，MCP 保持連線。[如何交還控制權](docs/ANDROID-PRIVATE-PLUGIN.md#從分享通知預覽)
- **預覽與停止**　首次取圖後，點分享通知可查看唯讀預覽。Android 11 以上也可從分享卡或長按桌面圖示選擇「顯示副螢幕泡泡」。停止分享會斷開隧道、撤銷操作憑據，並回收本次建立的臨時螢幕。手動選取的螢幕會保留。

## 快速開始

> [!IMPORTANT]
> **Beta 4 無法直接覆蓋安裝舊版。** GitHub 各預發布版使用不同的偵錯簽章。請先查看[更新方式](docs/README.md#安裝與更新)，保留原有資料。

1. 從 [GitHub Releases](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/releases) 下載 Android **APK · Debug**，安裝到測試裝置。啟動 [Shizuku](https://shizuku.rikka.app/guide/setup/) 並授權應用程式。
2. 依[私人插件接入指南](docs/ANDROID-PRIVATE-PLUGIN.md)設定手機分享和 ChatGPT 連線。也可以讓 [Dot 或 Codex 協助設定](docs/DEPLOY-PRIVATE-PLUGIN.md)。
3. 用[計算機驗證](docs/ANDROID-PRIVATE-PLUGIN.md#4-用計算機驗收最後停止分享)讀圖與點按，最後停止分享，確認插件無法再取得畫面。

### 資料與權限

手機主動連接 OpenAI 的隧道。MCP 負責提供工具與傳遞請求，Ruto 在 Android 上檢查授權並執行操作。ChatGPT 的工具確認與手機的分享授權分開管理。分享期間，讀取的畫面與文字會經由 OpenAI 傳輸，請避免分享敏感內容。

MCP 工具只操作已授權的副螢幕，失敗時不會在主螢幕重試。部分 App 的啟動或跳頁行為由 Android 決定。若目標 App 離開副螢幕，請暫停操作並在手機上確認。

## 從原始碼建置

要重現發布版，請先選取對應的[版本標籤](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/tags)。例如，Beta 4 的原始碼位於 [v1.9.23-beta.4](https://github.com/Bluenight-beta/Dot-Ruto-Bridge/tree/v1.9.23-beta.4)。

準備 JDK 21 和 Android SDK 36，設定 `JAVA_HOME` 與 `ANDROID_HOME`，在儲存庫根目錄執行以下指令。

```sh
bash tools/test-local.sh
bash tools/build-debug.sh :app:testDebugUnitTest
python3 tools/verify-apk.py app/build/outputs/apk/debug/app-debug.apk
```

APK 輸出至 `app/build/outputs/apk/debug/app-debug.apk`。依賴已快取時，建置指令可加 `--offline`。

開發入口包括[分享設定](app/src/main/java/com/rosan/ruto/ui/compose/DotBridgeDialog.kt)、[分享會話與取圖](app/src/main/java/com/rosan/ruto/dot/DotShareSession.kt)、[副螢幕生命週期](app/src/main/java/com/rosan/ruto/dot/DotShareState.kt)與 [MCP 工具定義](app/src/main/java/com/rosan/ruto/dot/DotMcpTunnel.kt)。

## 驗證狀態

[Beta 4 測試記錄](docs/RELEASES.md#beta-4)說明主動求助、通知與人工接管的驗證範圍。各廠牌的泡泡顯示、第三方 App 跳頁與實機效能仍待驗證。歷史版本請見[更新日誌](docs/RELEASES.md)。

回報問題前，請先查看[常見問題](docs/FAQ.md)和對應版本的驗收清單。請移除連線資訊、憑證與私人畫面。

## 致謝

本專案衍生自 [Ruto-GLM](https://github.com/iamr0s/Ruto-GLM/tree/24e54ff550719dbc1e083c41238b45255ea80e12)，感謝 iamr0s 與上游貢獻者建立 Android 多工與虛擬螢幕框架。

感謝 [Shizuku](https://shizuku.rikka.app/) 與 [Open-AutoGLM](https://github.com/zai-org/Open-AutoGLM) 專案。[Ruto Phone MCP](https://github.com/iamr0s/ruto-phone-mcp) 提供早期讀圖與操作的實作參考，[DroidBridge](https://github.com/zephyr7030/DroidBridge) 提供手機端 MCP 與出站隧道的設計參考。

感謝 GraceThings 的 [Bubble Notice](https://github.com/GraceThings/bubble-notice-android)。副螢幕預覽參考了該專案透過 Android 對話通知與桌面捷徑手動叫出泡泡的設計。

## 授權條款

Dot Ruto Bridge 沿用 [Ruto-GLM 的授權](https://github.com/iamr0s/Ruto-GLM/blob/24e54ff550719dbc1e083c41238b45255ea80e12/README.md)，採用 [Apache License 2.0](LICENSE)。

隨附的 [BoutiqueBitmap9x9 字型](app/src/main/assets/licenses/BoutiqueBitmap9x9.txt)與 [Material Icons](app/src/main/assets/third-party/Material-Icons-LICENSE.txt) 各自適用原授權條款。
