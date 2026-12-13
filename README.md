# Dot Ruto Bridge

一個從 Nothing 手機的使用情境出發、面向 Android 的非官方副螢幕橋接實驗。把要交給助理的 App 放到副螢幕，你可以查看操作、隨時停止，不必把主螢幕交出去。

## 從這裡開始

**Dot Ruto Bridge** 探索的是讓助理在手機上操作：由你啟動分享，經由私人 ChatGPT 自訂 MCP 和 Secure MCP Tunnel，讀取已分享的副螢幕，並在本次授權下打開 App 或點按。它並非 Nothing 專用；不同手機、Android 版本及 App 的相容性仍待驗證。

[Nothing 的 Essential App](https://nothing.community/d/65479) 也有 MCP，但它提供的是錄音與逐字稿等資料。兩邊的用途不同，目前沒有直接整合。

## 目前進度

本機測試版已驗證副螢幕讀圖、開啟計算機、點按以及行動網路連線。重開分享後的副螢幕穩定性、部分 App 跳回主螢幕的情況，以及舊中階裝置上的能效都還在整理。

這個公開 fork 目前提供專案介紹；本機 Bridge 改動尚未公開。這不是可下載的 Bridge 發行版，也沒有公開 APK 或 ChatGPT 插件。

## 上游與參考

- [Ruto-GLM](https://github.com/iamr0s/Ruto-GLM)：這個 fork 的 Android 基礎。感謝 iamr0s 與上游貢獻者。
- [Ruto Phone MCP](https://github.com/iamr0s/ruto-phone-mcp)：早期測試 Android 讀圖與操作的獨立專案。
- [DroidBridge](https://github.com/zephyr7030/DroidBridge)：手機端 MCP 與出站隧道的參考。

本專案與 Nothing 官方無關。
