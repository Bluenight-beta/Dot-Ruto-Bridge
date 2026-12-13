# Dot Ruto Bridge

讓 ChatGPT 在你指定的 Android 副螢幕上操作 App。你可以從手機查看進度，隨時停止分享。

**[Android 私人插件接入](docs/ANDROID-PRIVATE-PLUGIN.md)**　·　[從原始碼建置](#從原始碼建置)　·　[真機驗收清單](docs/SMOKE-TEST.md)

這是從 **Nothing 手機社群**的使用需求出發的非官方專案，與 Nothing 官方無關。其他品牌的 Android 裝置也可以使用，實際相容性取決於系統的多螢幕支援、權限服務和目標 App。

## 先用計算機試一次

在 Ruto 首頁開啟「LLM 模型」，點右上角 **Dot**。連好私人插件後，可以在 ChatGPT 提出這項測試。

> 在本次分享的臨時副螢幕開啟計算機。先確認畫面，再按一次 7，讀回結果。如果無法確認是副螢幕，就停下來。

ChatGPT 透過 MCP 選用工具，請求和結果經 Secure MCP Tunnel 傳輸。**Android 端的 Ruto 負責檢查授權、擷取畫面和執行操作。** 副螢幕截圖與可讀取的文字會經 OpenAI 傳送，請先用不含私人資料的畫面測試。

| 你在手機上做的事 | 本次分享的行為 |
| --- | --- |
| 選擇既有副螢幕 | 插件只能存取選中的副螢幕，無權建立或釋放螢幕。停止分享後仍保留原螢幕。 |
| 允許管理臨時副螢幕 | 收到建立請求後，Ruto 會等到畫面可讀才回報就緒。同一次分享重連時會嘗試重用原螢幕。 |
| 開啟「允許操作副螢幕」 | 允許在副螢幕啟動 App、點按、滑動、輸入或導覽。關閉此選項仍可讀取已分享的畫面。 |
| 點分享通知 | 首次讀取後，點通知即可在「螢幕控制」查看唯讀預覽。 |
| 按「停止分享」 | Ruto 會中斷隧道，讓操作憑據失效，並回收本次建立的臨時螢幕。 |

副螢幕操作失敗時，MCP 工具不會向主螢幕重送操作。部分 App 仍可能由 Android 導向其他螢幕。若目標在副螢幕消失，請停止操作並核對手機。Ruto 的本機除錯另有獨立的存取方式，請勿把本機除錯資訊交給插件。

## 驗證狀態

- **已驗證**　偵錯版建置、APK 內容檢查、本機通訊、座標換算、分享生命週期與離線 MCP 測試通過。Android 14 模擬器驗證了系統拒絕後的清理、既有螢幕保護，以及測試副螢幕連續兩張不同畫面的縮放取圖。
- **待真機驗證**　本版從 Shizuku 授權、真實隧道到 ChatGPT 點按的完整流程，第三方 App 冷啟動與跳頁，以及中階裝置的功耗、發熱和延遲。上面的計算機操作是驗收步驟。

## 從原始碼建置

準備 JDK 21 和 Android SDK 36，設定 `JAVA_HOME` 和 `ANDROID_HOME`，在儲存庫根目錄執行以下指令。

```sh
bash tools/test-local.sh
bash tools/build-debug.sh :app:testDebugUnitTest
python3 tools/verify-apk.py app/build/outputs/apk/debug/app-debug.apk
```

建置產物為 `app/build/outputs/apk/debug/app-debug.apk`。依賴已快取時，建置指令可加 `--offline`。請使用這個分叉的建置版本，才能看到 Dot 連線功能。

開發時可從[分享設定畫面](app/src/main/java/com/rosan/ruto/ui/compose/DotBridgeDialog.kt)、[會話與取圖](app/src/main/java/com/rosan/ruto/dot/DotShareSession.kt)、[副螢幕生命週期](app/src/main/java/com/rosan/ruto/dot/DotShareState.kt)和 [MCP 工具定義](app/src/main/java/com/rosan/ruto/dot/DotMcpTunnel.kt)開始。

## 上游、致謝與授權

本專案以 [Ruto-GLM 的 `24e54ff`](https://github.com/iamr0s/Ruto-GLM/tree/24e54ff550719dbc1e083c41238b45255ea80e12) 為基礎，保留上游 Git 歷史。感謝 iamr0s 與上游貢獻者提供 Android 多工與虛擬螢幕框架。本分叉加入副螢幕分享、私人 MCP 連線和逐次操作驗證。

- [上游 README](https://github.com/iamr0s/Ruto-GLM/blob/24e54ff550719dbc1e083c41238b45255ea80e12/README.md) 標示 Ruto 採用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。
- 感謝 [Shizuku](https://shizuku.rikka.app/) 與 [Open-AutoGLM](https://github.com/zai-org/Open-AutoGLM)。[Ruto Phone MCP](https://github.com/iamr0s/ruto-phone-mcp) 提供早期讀圖與操作參考，[DroidBridge](https://github.com/zephyr7030/DroidBridge) 提供手機端 MCP 與出站隧道的實作參考。
- 隨附資源的授權見 [BoutiqueBitmap9x9 字型](app/src/main/assets/licenses/BoutiqueBitmap9x9.txt)及 [Material Icons](app/src/main/assets/third-party/Material-Icons-LICENSE.txt)。
