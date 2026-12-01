package com.alexspina.ambratube.parental;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import com.alexspina.ambratube.parental.ParentalPolicy.ChannelEntry;
import com.alexspina.ambratube.parental.ParentalPolicy.Profile;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Serializes, deserializes, imports/exports, and syncs {@link ParentalPolicy}
 * using Schema v1 JSON ({@code ambratube-parental.json}).
 * Implemented with pure-Java RFC 8259 JSON handling so both Android runtime and
 * JVM unit tests execute cleanly without external or stubbed JSON libraries.
 * Parent PIN hashes are strictly local and never included in exported JSON.
 */
public final class ParentalPolicyJson {
    private static final String TAG = ParentalPolicyJson.class.getSimpleName();
    public static final String FILE_NAME = "ambratube-parental.json";

    public interface SyncCallback {
        void onSuccess(ParentalPolicy policy);
        void onError(String message);
    }

    private ParentalPolicyJson() {
    }

    public static String toJson(ParentalPolicy policy) {
        ParentalPolicy source = policy != null ? policy : new ParentalPolicy();
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");
        appendField(sb, "schemaVersion", ParentalPolicy.CURRENT_SCHEMA_VERSION, true);
        appendStringField(sb, "profile", source.profile.name(), true);
        appendField(sb, "blockAgeRestricted", source.blockAgeRestricted, true);
        appendField(sb, "blockShorts", source.blockShorts, true);
        appendField(sb, "blockLive", source.blockLive, true);
        appendField(sb, "disableSearch", source.disableSearch, true);
        appendField(sb, "disableSuggestions", source.disableSuggestions, true);
        appendField(sb, "useDefaultKeywordPresets", source.useDefaultKeywordPresets, true);

        sb.append("  \"blockedKeywords\": ");
        appendStringArray(sb, source.blockedKeywords);
        sb.append(",\n");

        sb.append("  \"approvedChannels\": ");
        appendChannelArray(sb, source.approvedChannels);
        sb.append(",\n");

        sb.append("  \"blockedChannels\": ");
        appendChannelArray(sb, source.blockedChannels);
        sb.append(",\n");

        appendField(sb, "dailyLimitMinutes", Math.max(0, source.dailyLimitMinutes), true);
        appendField(sb, "allowedStartHour", clampHourOrDisabled(source.allowedStartHour), true);
        appendField(sb, "allowedEndHour", clampHourOrDisabled(source.allowedEndHour), false);
        sb.append("}");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    public static ParentalPolicy fromJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty parental policy JSON");
        }
        Object parsed = new JsonParser(json).parse();
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("Root JSON value must be an object");
        }
        Map<String, Object> root = (Map<String, Object>) parsed;

        int version = optInt(root, "schemaVersion", 1);
        if (version < 1 || version > ParentalPolicy.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported schemaVersion: " + version);
        }

        ParentalPolicy policy = new ParentalPolicy();
        policy.schemaVersion = version;
        policy.profile = Profile.fromString(optString(root, "profile", Profile.OFF.name()));
        policy.blockAgeRestricted = optBoolean(root, "blockAgeRestricted", false);
        policy.blockShorts = optBoolean(root, "blockShorts", false);
        policy.blockLive = optBoolean(root, "blockLive", false);
        policy.disableSearch = optBoolean(root, "disableSearch", false);
        policy.disableSuggestions = optBoolean(root, "disableSuggestions", false);
        policy.useDefaultKeywordPresets = optBoolean(root, "useDefaultKeywordPresets", true);

        Object keywordsObj = root.get("blockedKeywords");
        if (keywordsObj instanceof List) {
            for (Object item : (List<?>) keywordsObj) {
                if (item instanceof String) {
                    policy.addBlockedKeyword((String) item);
                }
            }
        }

        parseChannels(root.get("approvedChannels"), policy, true);
        parseChannels(root.get("blockedChannels"), policy, false);

        policy.dailyLimitMinutes = Math.max(0, optInt(root, "dailyLimitMinutes", 0));
        policy.allowedStartHour = clampHourOrDisabled(optInt(root, "allowedStartHour", -1));
        policy.allowedEndHour = clampHourOrDisabled(optInt(root, "allowedEndHour", -1));
        return policy;
    }

    public static File getLocalExportFile(Context context) {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) {
            dir = context.getFilesDir();
        }
        return new File(dir, FILE_NAME);
    }

    public static String exportToLocalFile(Context context, ParentalPolicy policy) throws IOException {
        File target = getLocalExportFile(context);
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        byte[] bytes = toJson(policy).getBytes(Charset.forName("UTF-8"));
        try (FileOutputStream fos = new FileOutputStream(target)) {
            fos.write(bytes);
        }
        return target.getAbsolutePath();
    }

    public static ParentalPolicy importFromLocalFile(Context context) throws IOException {
        File source = getLocalExportFile(context);
        if (!source.exists()) {
            throw new IOException("File not found: " + source.getAbsolutePath());
        }
        String raw = readUtf8File(source);
        ParentalPolicy policy = fromJson(raw);
        ParentalConfigData.instance(context).setPolicy(policy);
        return policy;
    }

    public static void syncFromUrlAsync(Context context, String url, SyncCallback callback) {
        final Context appContext = context.getApplicationContext();
        final Handler mainHandler = new Handler(Looper.getMainLooper());

        if (url == null || url.trim().isEmpty()) {
            postError(mainHandler, callback, "URL is empty");
            return;
        }

        Request request;
        try {
            request = new Request.Builder().url(url.trim()).build();
        } catch (IllegalArgumentException e) {
            postError(mainHandler, callback, e.getMessage());
            return;
        }

        OkHttpClient client = OkHttpManager.instance().getClient();
        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                Log.e(TAG, "Remote parental sync failed: %s", e.getMessage());
                postError(mainHandler, callback, e.getMessage() != null ? e.getMessage() : "Network error");
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                try (ResponseBody body = response.body()) {
                    if (!response.isSuccessful() || body == null) {
                        postError(mainHandler, callback, "HTTP " + response.code());
                        return;
                    }
                    String payload = body.string();
                    ParentalPolicy policy = fromJson(payload);
                    ParentalConfigData.instance(appContext).setPolicy(policy);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess(policy));
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Failed to parse remote parental JSON: %s", e.getMessage());
                    postError(mainHandler, callback, e.getMessage() != null ? e.getMessage() : "Parse error");
                }
            }
        });
    }

    public static void syncOnStartupIfEnabled(Context context) {
        if (context == null) {
            return;
        }
        ParentalConfigData config = ParentalConfigData.instance(context);
        if (!config.isAutoSyncOnStartup()) {
            return;
        }
        String url = config.getRemoteConfigUrl();
        if (url == null || url.trim().isEmpty()) {
            return;
        }
        syncFromUrlAsync(context, url, new SyncCallback() {
            @Override
            public void onSuccess(ParentalPolicy policy) {
                Log.i(TAG, "Startup parental policy synced successfully");
            }

            @Override
            public void onError(String message) {
                Log.w(TAG, "Startup parental sync skipped: %s", message);
            }
        });
    }

    // ---- Serialization Helpers ----

    private static void appendField(StringBuilder sb, String key, Object value, boolean comma) {
        sb.append("  ");
        appendJsonString(sb, key);
        sb.append(": ").append(value);
        sb.append(comma ? ",\n" : "\n");
    }

    private static void appendStringField(StringBuilder sb, String key, String value, boolean comma) {
        sb.append("  ");
        appendJsonString(sb, key);
        sb.append(": ");
        appendJsonString(sb, value);
        sb.append(comma ? ",\n" : "\n");
    }

    private static void appendStringArray(StringBuilder sb, List<String> items) {
        List<String> valid = new ArrayList<>();
        for (String item : items) {
            if (item != null && !item.trim().isEmpty()) {
                valid.add(item.trim());
            }
        }
        if (valid.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append("[\n");
        for (int i = 0; i < valid.size(); i++) {
            sb.append("    ");
            appendJsonString(sb, valid.get(i));
            sb.append(i + 1 < valid.size() ? ",\n" : "\n");
        }
        sb.append("  ]");
    }

    private static void appendChannelArray(StringBuilder sb, List<ChannelEntry> entries) {
        List<ChannelEntry> valid = new ArrayList<>();
        for (ChannelEntry entry : entries) {
            if (entry != null && (entry.id != null || entry.name != null)) {
                valid.add(entry);
            }
        }
        if (valid.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append("[\n");
        for (int i = 0; i < valid.size(); i++) {
            ChannelEntry entry = valid.get(i);
            sb.append("    {");
            boolean hasId = entry.id != null;
            boolean hasName = entry.name != null;
            if (hasId) {
                sb.append("\"id\": ");
                appendJsonString(sb, entry.id);
                if (hasName) {
                    sb.append(", ");
                }
            }
            if (hasName) {
                sb.append("\"name\": ");
                appendJsonString(sb, entry.name);
            }
            sb.append("}");
            sb.append(i + 1 < valid.size() ? ",\n" : "\n");
        }
        sb.append("  ]");
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        if (s == null) {
            sb.append("null");
            return;
        }
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    // ---- Deserialization Helpers ----

    @SuppressWarnings("unchecked")
    private static void parseChannels(Object raw, ParentalPolicy policy, boolean approved) {
        if (!(raw instanceof List)) {
            return;
        }
        for (Object item : (List<?>) raw) {
            String id = null;
            String name = null;
            if (item instanceof Map) {
                Map<String, Object> obj = (Map<String, Object>) item;
                id = optString(obj, "id", null);
                name = optString(obj, "name", null);
            } else if (item instanceof String) {
                name = (String) item;
            }
            if (approved) {
                policy.addApprovedChannel(id, name);
            } else {
                policy.addBlockedChannel(id, name);
            }
        }
    }

    private static String optString(Map<String, Object> map, String key, String def) {
        Object val = map.get(key);
        return val instanceof String ? (String) val : def;
    }

    private static boolean optBoolean(Map<String, Object> map, String key, boolean def) {
        Object val = map.get(key);
        return val instanceof Boolean ? (Boolean) val : def;
    }

    private static int optInt(Map<String, Object> map, String key, int def) {
        Object val = map.get(key);
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        return def;
    }

    private static int clampHourOrDisabled(int hour) {
        if (hour < 0 || hour > 23) {
            return -1;
        }
        return hour;
    }

    private static String readUtf8File(File file) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read;
            while ((read = fis.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
        return new String(out.toByteArray(), Charset.forName("UTF-8"));
    }

    private static void postError(Handler handler, SyncCallback callback, String message) {
        if (callback != null) {
            handler.post(() -> callback.onError(message));
        }
    }

    /**
     * Minimal, strict RFC 8259 recursive-descent JSON parser.
     */
    private static final class JsonParser {
        private final String mSrc;
        private int mPos;

        JsonParser(String src) {
            mSrc = src;
        }

        Object parse() {
            skipWhitespace();
            Object value = parseValue();
            skipWhitespace();
            if (mPos != mSrc.length()) {
                throw error("Unexpected trailing characters at position " + mPos);
            }
            return value;
        }

        private Object parseValue() {
            skipWhitespace();
            if (mPos >= mSrc.length()) {
                throw error("Unexpected end of JSON");
            }
            char c = mSrc.charAt(mPos);
            switch (c) {
                case '{':
                    return parseObject();
                case '[':
                    return parseArray();
                case '"':
                    return parseString();
                case 't':
                    expectLiteral("true");
                    return Boolean.TRUE;
                case 'f':
                    expectLiteral("false");
                    return Boolean.FALSE;
                case 'n':
                    expectLiteral("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return parseNumber();
                    }
                    throw error("Unexpected character '" + c + "' at position " + mPos);
            }
        }

        private Map<String, Object> parseObject() {
            expectChar('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                mPos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw error("Expected string key at position " + mPos);
                }
                String key = parseString();
                skipWhitespace();
                expectChar(':');
                Object val = parseValue();
                map.put(key, val);
                skipWhitespace();
                if (peek('}')) {
                    mPos++;
                    return map;
                }
                expectChar(',');
            }
        }

        private List<Object> parseArray() {
            expectChar('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                mPos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(']')) {
                    mPos++;
                    return list;
                }
                expectChar(',');
            }
        }

        private String parseString() {
            expectChar('"');
            StringBuilder sb = new StringBuilder();
            while (mPos < mSrc.length()) {
                char c = mSrc.charAt(mPos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (mPos >= mSrc.length()) {
                        throw error("Unterminated escape sequence");
                    }
                    char esc = mSrc.charAt(mPos++);
                    switch (esc) {
                        case '"':
                            sb.append('"');
                            break;
                        case '\\':
                            sb.append('\\');
                            break;
                        case '/':
                            sb.append('/');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (mPos + 4 > mSrc.length()) {
                                throw error("Invalid unicode escape at position " + mPos);
                            }
                            String hex = mSrc.substring(mPos, mPos + 4);
                            mPos += 4;
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException e) {
                                throw error("Invalid hex in unicode escape: " + hex);
                            }
                            break;
                        default:
                            throw error("Invalid escape '\\" + esc + "'");
                    }
                } else if (c < 0x20) {
                    throw error("Unescaped control character in string");
                } else {
                    sb.append(c);
                }
            }
            throw error("Unterminated string");
        }

        private Number parseNumber() {
            int start = mPos;
            if (mSrc.charAt(mPos) == '-') {
                mPos++;
            }
            if (mPos >= mSrc.length() || !Character.isDigit(mSrc.charAt(mPos))) {
                throw error("Invalid number at position " + start);
            }
            while (mPos < mSrc.length() && Character.isDigit(mSrc.charAt(mPos))) {
                mPos++;
            }
            boolean isFloat = false;
            if (mPos < mSrc.length() && mSrc.charAt(mPos) == '.') {
                isFloat = true;
                mPos++;
                if (mPos >= mSrc.length() || !Character.isDigit(mSrc.charAt(mPos))) {
                    throw error("Invalid fraction at position " + mPos);
                }
                while (mPos < mSrc.length() && Character.isDigit(mSrc.charAt(mPos))) {
                    mPos++;
                }
            }
            if (mPos < mSrc.length() && (mSrc.charAt(mPos) == 'e' || mSrc.charAt(mPos) == 'E')) {
                isFloat = true;
                mPos++;
                if (mPos < mSrc.length() && (mSrc.charAt(mPos) == '+' || mSrc.charAt(mPos) == '-')) {
                    mPos++;
                }
                if (mPos >= mSrc.length() || !Character.isDigit(mSrc.charAt(mPos))) {
                    throw error("Invalid exponent at position " + mPos);
                }
                while (mPos < mSrc.length() && Character.isDigit(mSrc.charAt(mPos))) {
                    mPos++;
                }
            }
            String token = mSrc.substring(start, mPos);
            try {
                return isFloat ? Double.valueOf(token) : Long.valueOf(token);
            } catch (NumberFormatException e) {
                throw error("Invalid numeric value: " + token);
            }
        }

        private void expectLiteral(String literal) {
            if (!mSrc.startsWith(literal, mPos)) {
                throw error("Expected '" + literal + "' at position " + mPos);
            }
            mPos += literal.length();
        }

        private void expectChar(char expected) {
            if (mPos >= mSrc.length() || mSrc.charAt(mPos) != expected) {
                throw error("Expected '" + expected + "' at position " + mPos);
            }
            mPos++;
        }

        private boolean peek(char c) {
            return mPos < mSrc.length() && mSrc.charAt(mPos) == c;
        }

        private void skipWhitespace() {
            while (mPos < mSrc.length()) {
                char c = mSrc.charAt(mPos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    mPos++;
                } else {
                    break;
                }
            }
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message);
        }
    }
}
