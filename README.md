# Dot Ruto Bridge

這是唯一在維護的 Android 原始碼。基於 Ruto-GLM 的 `24e54ff`，保留上游 Git 歷史；沒有遠端，不會自動上傳。舊實驗的原目錄仍在專案上層；舊 APK 不再常駐，見 `../archive/HISTORY.md`。

## 建置與測試

- JDK 21、Android SDK 36。設定 `JAVA_HOME`、`ANDROID_HOME`，執行 `bash tools/build-debug.sh`。依賴已快取時可加 `--offline`。
- 本機通訊與畫面座標測試：`bash tools/test-local.sh`。
- APK 內容檢查：`python3 tools/verify-apk.py app/build/outputs/apk/debug/app-debug.apk`。
- 真機手動驗收與權限邊界：見 [SMOKE-TEST.md](docs/SMOKE-TEST.md)。
- 輸出：`app/build/outputs/apk/debug/app-debug.apk`。有線調試時，對核對過的手機用 `adb -d install -r`，不要卸載重裝或清除資料。

## 從哪裡改

| 範圍 | 檔案 |
| --- | --- |
| 分享控制台、狀態與畫面配置 | `ui/compose/DotBridgeDialog.kt` |
| 時效選項、純介面元件 | `ui/compose/DotBridgeComponents.kt` |
| 本機除錯資訊的匯出，不含憑證 | `ui/compose/DotBridgeDiagnostics.kt` |
| 分享與中止、副螢幕生命週期 | `dot/DotShareController.kt`、`dot/DotShareSession.kt` |
| OpenAI 出站隧道與工具清單 | `dot/DotMcpTunnel.kt` |
| 憑證的本機加密保存 | `dot/DotMcpCredentialStore.kt` |
| 英文、簡中、繁中文案 | `app/src/main/res/values*` |
| 歷史原型和試驗筆記 | `../archive/HISTORY.md`，不在工作目錄或 APK |

Kotlin 路徑從 `app/src/main/java/com/rosan/ruto/` 起算。上游 README 和圖片保留在上游 Git 歷史和封存；此頁才是目前操作入口。以後的嘗試用 Git 分支，驗收後再合回 `main`，不再為每版複製整棵來源樹。不要提交金鑰、簽章檔、私人截圖或 APK。
