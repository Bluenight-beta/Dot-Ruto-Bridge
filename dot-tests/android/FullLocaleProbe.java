package bridge.test;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.LocaleConfig;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.LocaleList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public class FullLocaleProbe extends Instrumentation {
    @Override public void onCreate(Bundle args) { start(); }
    @Override public void onStart() {
        Bundle r = new Bundle();
        try {
            Context target = getTargetContext();
            LocaleConfig cfg = new LocaleConfig(target);
            LocaleList available = cfg.getSupportedLocales();
            String[] tags = {"en", "zh-Hans-CN", "zh-Hant-TW"};
            if (cfg.getStatus() != LocaleConfig.STATUS_SUCCESS || available == null
                || !new LinkedHashSet<>(Arrays.asList(available.toLanguageTags().split(",")))
                    .equals(new LinkedHashSet<>(Arrays.asList(tags)))) throw new AssertionError("System languages mismatch");
            String[] keys = {"ruto_home", "ruto_permission_connected", "ruto_llm_models", "ruto_screens",
                "ruto_conversations", "ruto_welcome", "ruto_show_api_key", "dot_bridge_049", "ruto_select_app",
                "ruto_dot_preview", "ruto_keep_alive_title"};
            String[][] expected = {
                {"Dashboard", "Permission service connected", "LLM models", "Displays", "Conversations",
                    "Welcome to Ruto", "Show API Key", "Show Token", "Select an app", "Dot secondary display preview", "Ruto service"},
                {"首页", "权限服务已连接", "LLM 模型", "屏幕", "对话",
                    "欢迎使用 Ruto", "显示 API Key", "显示 Token", "选择应用", "Dot 副屏预览", "Ruto 服务"},
                {"首頁", "權限服務已連線", "LLM 模型", "螢幕", "對話",
                    "歡迎使用 Ruto", "顯示 API Key", "顯示 Token", "選擇應用程式", "Dot 副螢幕預覽", "Ruto 服務"}
            };
            for (int i=0; i<tags.length; i++) {
                Configuration c = new Configuration(target.getResources().getConfiguration());
                c.setLocales(new LocaleList(Locale.forLanguageTag(tags[i])));
                Context localized = target.createConfigurationContext(c);
                for (int j=0; j<keys.length; j++) {
                    int id = target.getResources().getIdentifier(keys[j], "string", target.getPackageName());
                    String got = localized.getString(id);
                    if (!expected[i][j].equals(got)) throw new AssertionError(tags[i] + " " + keys[j] + ": " + got);
                }
                int id = target.getResources().getIdentifier("ruto_display_name_format", "string", target.getPackageName());
                String got = localized.getString(id, 42, "ProbeName");
                if (!got.contains("42") || !got.contains("ProbeName")) throw new AssertionError("Display formatting");
            }
            r.putString("stream", "FULL_LOCALE_PASS 33 labels across en, zh-Hans-CN, zh-Hant-TW; dynamic display label passed\n");
            finish(Activity.RESULT_OK, r);
        } catch (Throwable e) {
            r.putString("stream", "FULL_LOCALE_FAIL " + android.util.Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED, r);
        }
    }
}
