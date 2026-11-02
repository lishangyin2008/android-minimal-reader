package com.quietreader.app;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;


import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * 网络书追加（{@code BookStore.appendNetworkText(long, String)} / {@code BookStore.contains(long)}）的测试。
 *
 * <p><b>这里真正验证了什么：</b>测试用 {@code javax.tools} 现场编译真实的
 * {@code app/src/main/java/com/quietreader/app/BookStore.java}（连同它依赖的 Book / ShelfGroup /
 * TxtBook），编译目标是本文件里生成的一组最小 Android 桩（Context / Cursor / SQLiteDatabase 等，
 * 只是空壳）。编译通过本身就说明 BookStore.java 自洽可编译；随后用反射调用其中<b>纯 Java</b>
 * 的追加辅助方法，逐项检查真实行为：章节文本清理、可读字数、重试时的整段/部分去重、UTF-8 落盘与
 * SHA-256、字节上限、旧前缀原样保留、BOM/GB18030 解码、文件名安全与唯一性。
 *
 * <p><b>这里没有验证什么（明确列出，不当作通过）：</b>真正的 SQLite 事务、UNIQUE hash 约束下的
 * 回滚、以及“数据库失败时旧文件仍在”的端到端行为需要 Android 运行时（真机或模拟器），本环境没有，
 * 相关项只打印 SKIP。SKIP 不算通过。
 *
 * <p>直接跑（无需 Android SDK，只需 JDK）：
 * <pre>
 * .tools/jdk/bin/javac.exe -encoding UTF-8 -d out tests/NetworkTextAppendTest.java
 * .tools/jdk/bin/java.exe -Dfile.encoding=UTF-8 -cp out com.quietreader.app.NetworkTextAppendTest .
 * </pre>
 * 失败抛 AssertionError（退出码 1），全部通过退出码 0。
 */
public final class NetworkTextAppendTest {

    private static int checks;
    private static int fails;
    private static int skips;

    /** 桌面编译出的 BookStore，以及它的临时工作目录（结束时清理）。 */
    private static URLClassLoader storeLoader;
    private static Path storeWorkDir;
    private static final List<File> TEMP_DIRS = new ArrayList<>();

    private static final Charset GB = Charset.forName("GB18030");

    // ------------------------------------------------------------- harness

    static void check(String name, boolean ok) {
        check(name, ok, "");
    }

    static void check(String name, boolean ok, String detail) {
        checks++;
        if (ok) {
            System.out.println("PASS  " + name);
        } else {
            fails++;
            System.out.println("FAIL  " + name + (detail == null || detail.isEmpty() ? "" : "  <-- " + vis(detail)));
        }
    }

    static void eq(String name, Object expected, Object actual) {
        check(name, Objects.equals(expected, actual),
                "expected=[" + vis(String.valueOf(expected)) + "] actual=[" + vis(String.valueOf(actual)) + "]");
    }

    /** 本环境无法验证的项：只报告，不计为通过。 */
    static void skip(String reason) {
        skips++;
        System.out.println("SKIP  " + reason + "  <-- 未验证，不计为通过");
    }

    static String vis(String s) {
        if (s == null) return "null";
        String r = s.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n")
                .replace("\t", "\\t").replace("\u3000", "[ID]").replace("\uFEFF", "[BOM]")
                .replace("\u0000", "\\0");
        return r.length() <= 120 ? r : r.substring(0, 120) + "...(len=" + r.length() + ")";
    }

    static File tempDir(String prefix) throws IOException {
        File dir = Files.createTempDirectory(prefix).toFile();
        TEMP_DIRS.add(dir);
        return dir;
    }

    /** 环境缺少 JDK 编译器时使用：跳过而不是假装通过。 */
    static final class SkipCheck extends Exception {
        SkipCheck(String message) {
            super(message);
        }
    }

    /** 被测源码真的有问题时使用：计为失败。 */
    static final class CheckFailure extends Exception {
        CheckFailure(String message) {
            super(message);
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        System.out.println("== NetworkTextAppendTest ==");
        System.out.println("项目根目录：" + root);


        behaviour(root);

        System.out.println("== 结果：检查 " + checks + " 项，失败 " + fails + " 项，跳过 " + skips + " 项 ==");
        System.out.println("注意：SQLite 事务 / UNIQUE 冲突回滚 / 真实文件替换的端到端行为在本环境未验证（见 SKIP 项），不算通过。");
        cleanup();
        if (fails > 0) throw new AssertionError(fails + " 项检查失败");
    }

    // -------------------------------------------------- 被测源码加载

    /**
     * 生成最小 Android 桩源码，编译真实 BookStore.java 及其纯 Java 依赖，返回加载好的类。
     * 编译失败是真实失败（BookStore.java 或桩之间确实对不上），不会降级成 SKIP。
     */
    static Class<?> loadBookStore(Path root) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new SkipCheck("当前 JVM 没有 javac（需要 JDK 而不是 JRE）");

        Path appDir = root.resolve("app/src/main/java/com/quietreader/app");
        List<File> sources = new ArrayList<>();
        for (String name : new String[]{"BookStore.java", "Book.java", "ShelfGroup.java", "TxtBook.java"}) {
            File file = appDir.resolve(name).toFile();
            if (!file.isFile()) throw new CheckFailure("找不到被测源文件 " + file);
            sources.add(file);
        }

        storeWorkDir = Files.createTempDirectory("qr-append-test");
        Path stubDir = storeWorkDir.resolve("stub-src");
        Path outDir = storeWorkDir.resolve("out");
        Files.createDirectories(outDir);
        sources.addAll(writeAndroidStubs(stubDir));

        List<String> options = new ArrayList<>();
        options.add("-encoding");
        options.add("UTF-8");
        options.add("-nowarn");
        options.add("-d");
        options.add(outDir.toString());
        for (File source : sources) options.add(source.getPath());

        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        PrintStream errors = new PrintStream(diagnostics, true, StandardCharsets.UTF_8);
        int result = compiler.run(null, null, errors, options.toArray(new String[0]));
        errors.close();
        if (result != 0) {
            throw new CheckFailure("BookStore.java 未能编译（桩需要跟进或源码有误）：\n"
                    + diagnostics.toString("UTF-8"));
        }

        storeLoader = new URLClassLoader(new URL[]{outDir.toUri().toURL()},
                ClassLoader.getPlatformClassLoader());
        return Class.forName("com.quietreader.app.BookStore", true, storeLoader);
    }

    /** 写出一组空壳 Android 类；只为让 BookStore.java 在桌面 JVM 上编译、加载。 */
    static List<File> writeAndroidStubs(Path sourceRoot) throws IOException {
        List<File> files = new ArrayList<>();
        files.add(stub(sourceRoot, "android/content/Context.java",
                "package android.content;\n"
                        + "import java.io.File;\n"
                        + "public class Context {\n"
                        + "    public Context getApplicationContext() { return this; }\n"
                        + "    public File getFilesDir() { return new File(\".\"); }\n"
                        + "    public android.content.res.AssetManager getAssets() { return null; }\n"
                        + "}\n"));
        files.add(stub(sourceRoot, "android/content/res/AssetManager.java",
                "package android.content.res;\n"
                        + "import java.io.IOException;\n"
                        + "import java.io.InputStream;\n"
                        + "public class AssetManager {\n"
                        + "    public InputStream open(String name) throws IOException { throw new IOException(name); }\n"
                        + "}\n"));
        files.add(stub(sourceRoot, "android/content/ContentValues.java",
                "package android.content;\n"
                        + "public class ContentValues {\n"
                        + "    public void put(String key, Object value) { }\n"
                        + "}\n"));
        files.add(stub(sourceRoot, "android/database/Cursor.java",
                "package android.database;\n"
                        + "public interface Cursor extends java.io.Closeable {\n"
                        + "    boolean moveToFirst();\n"
                        + "    boolean moveToNext();\n"
                        + "    long getLong(int columnIndex);\n"
                        + "    int getInt(int columnIndex);\n"
                        + "    String getString(int columnIndex);\n"
                        + "    boolean isNull(int columnIndex);\n"
                        + "    int getColumnIndex(String columnName);\n"
                        + "    int getColumnIndexOrThrow(String columnName);\n"
                        + "    @Override void close();\n"
                        + "}\n"));
        files.add(stub(sourceRoot, "android/database/sqlite/SQLiteStatement.java",
                "package android.database.sqlite;\n"
                        + "public class SQLiteStatement {\n"
                        + "    public void bindLong(int index, long value) { }\n"
                        + "    public int executeUpdateDelete() { return 0; }\n"
                        + "    public void close() { }\n"
                        + "}\n"));
        files.add(stub(sourceRoot, "android/database/sqlite/SQLiteDatabase.java",
                "package android.database.sqlite;\n"
                        + "import android.content.ContentValues;\n"
                        + "import android.database.Cursor;\n"
                        + "public class SQLiteDatabase {\n"
                        + "    public Cursor query(String table, String[] columns, String selection,\n"
                        + "                         String[] selectionArgs, String groupBy, String having,\n"
                        + "                         String orderBy) { return null; }\n"
                        + "    public Cursor query(String table, String[] columns, String selection,\n"
                        + "                         String[] selectionArgs, String groupBy, String having,\n"
                        + "                         String orderBy, String limit) { return null; }\n"
                        + "    public Cursor rawQuery(String sql, String[] selectionArgs) { return null; }\n"
                        + "    public long insert(String table, String nullColumnHack, ContentValues values) { return -1; }\n"
                        + "    public int update(String table, ContentValues values, String whereClause,\n"
                        + "                      String[] whereArgs) { return 0; }\n"
                        + "    public int delete(String table, String whereClause, String[] whereArgs) { return 0; }\n"
                        + "    public SQLiteStatement compileStatement(String sql) { return null; }\n"
                        + "    public void beginTransaction() { }\n"
                        + "    public void setTransactionSuccessful() { }\n"
                        + "    public void endTransaction() { }\n"
                        + "    public void execSQL(String sql) { }\n"
                        + "}\n"));
        files.add(stub(sourceRoot, "android/database/sqlite/SQLiteOpenHelper.java",
                "package android.database.sqlite;\n"
                        + "import android.content.Context;\n"
                        + "public abstract class SQLiteOpenHelper {\n"
                        + "    private final SQLiteDatabase database = new SQLiteDatabase();\n"
                        + "    public SQLiteOpenHelper(Context context, String name, Object factory, int version) { }\n"
                        + "    public SQLiteDatabase getReadableDatabase() { return database; }\n"
                        + "    public SQLiteDatabase getWritableDatabase() { return database; }\n"
                        + "    public abstract void onCreate(SQLiteDatabase database);\n"
                        + "    public abstract void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion);\n"
                        + "    public void onDowngrade(SQLiteDatabase database, int oldVersion, int newVersion) { }\n"
                        + "}\n"));
        return files;
    }

    static File stub(Path sourceRoot, String relative, String content) throws IOException {
        Path file = sourceRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file.toFile();
    }

    static Object call(Class<?> owner, String name, Class<?>[] types, Object[] args) throws Exception {
        Method method = owner.getDeclaredMethod(name, types);
        method.setAccessible(true);
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw wrapped;
        }
    }

    static String text(Class<?> owner, String method, String argument) throws Exception {
        return (String) call(owner, method, new Class<?>[]{String.class}, new Object[]{argument});
    }

    static boolean flag(Class<?> owner, String method, String first, String second) throws Exception {
        return Boolean.TRUE.equals(call(owner, method,
                new Class<?>[]{String.class, String.class}, new Object[]{first, second}));
    }

    static int overlap(Class<?> owner, String prefix, String addition) throws Exception {
        return ((Integer) call(owner, "appendedOverlap",
                new Class<?>[]{String.class, String.class}, new Object[]{prefix, addition})).intValue();
    }

    /** 一章的形态：标题行 + 正文行。正文长度可调，用来越过“最短重叠”门槛。 */
    static String chapter(String heading, char fill, int bodyChars) {
        StringBuilder text = new StringBuilder(heading).append('\n');
        for (int i = 0; i < bodyChars; i++) text.append(fill);
        return text.toString();
    }

    // ------------------------------------------------- 行为检查（纯 Java 部分）

    static void behaviour(Path root) {
        Class<?> store;
        try {
            store = loadBookStore(root);
        } catch (SkipCheck environment) {
            skip("BookStore 纯 Java 行为检查（" + environment.getMessage() + "）");
            return;
        } catch (CheckFailure failed) {
            check("BookStore.java 能编译并加载", false, failed.getMessage());
            return;
        } catch (Exception broken) {
            check("BookStore.java 能编译并加载", false, broken.getClass().getName() + ": " + broken.getMessage());
            return;
        }
        check("BookStore.java 能在桌面桩上编译并加载（源码自洽）", true);

        try {
            appendedTextCleaning(store);
            readableCounts(store);
            retryTail(store);
            retryOverlap(store);
            fileWriting(store);
            prefixDecoding(store);
            fileNames(store);
        } catch (NoSuchMethodException missing) {
            check("追加辅助方法存在", false, missing.getMessage());
        } catch (Exception broken) {
            check("行为检查执行完毕", false, broken.getClass().getName() + ": " + broken.getMessage());
        }

        skip("SQLite 事务内读取行 + UNIQUE hash 冲突回滚（需要 Android 运行时或模拟器）");
        skip("appendNetworkText 端到端：旧文件保留、行更新、提交后才删旧文件（同上）");
        skip("contains(long) 查询真实数据库（同上）");
    }

    static void appendedTextCleaning(Class<?> store) throws Exception {
        eq("cleanAppendedText(null) = null", null, text(store, "cleanAppendedText", null));
        eq("cleanAppendedText(\"\") = null", null, text(store, "cleanAppendedText", ""));
        eq("cleanAppendedText(纯空白) = null", null, text(store, "cleanAppendedText", " \t\n\u3000 "));
        eq("cleanAppendedText 归一化 CRLF 并去掉首尾空白",
                "第一章 归途\n\n正文第一段。",
                text(store, "cleanAppendedText", "第一章 归途\r\n\r\n正文第一段。\r\n"));
        eq("cleanAppendedText 去掉首行全角缩进（追更页会在前面垫空行）",
                "正文",
                text(store, "cleanAppendedText", "\n\n\u3000\u3000正文\n\n"));
        eq("cleanAppendedText 移除 NUL",
                "甲乙",
                text(store, "cleanAppendedText", "甲\u0000乙"));
        eq("cleanAppendedText 保留段落间空行（章节标题+正文可分段）",
                "第一章\n\n正文甲\n\n正文乙",
                text(store, "cleanAppendedText", "第一章\n\n正文甲\n\n正文乙"));
    }

    static void readableCounts(Class<?> store) throws Exception {
        eq("readableChars 标题+空格", Integer.valueOf(5),
                call(store, "readableChars", new Class<?>[]{String.class},
                        new Object[]{"第一章 归途"}));
        eq("readableChars 全角缩进/换行/制表符不计",
                Integer.valueOf(2),
                call(store, "readableChars", new Class<?>[]{String.class},
                        new Object[]{"\u3000\u3000正文\n\t"}));
        eq("readableChars BOM/零宽空格不计",
                Integer.valueOf(0),
                call(store, "readableChars", new Class<?>[]{String.class},
                        new Object[]{"\uFEFF\u200B"}));
        eq("readableChars(null) = 0",
                Integer.valueOf(0),
                call(store, "readableChars", new Class<?>[]{String.class}, new Object[]{null}));
    }

    static void retryTail(Class<?> store) throws Exception {
        String prefix = "书名：追更\n作者：某人\n第一章 起\n\u3000\u3000旧正文。";
        String addition = "第二章 承\n\u3000\u3000新正文。";
        check("重试判定：正文尾部就是本次 payload → 视为已追加",
                flag(store, "alreadyAppendedTail", prefix + "\n" + addition, addition));
        check("重试判定：尾部多一个换行也算已追加",
                flag(store, "alreadyAppendedTail", prefix + "\n" + addition + "\n", addition));
        check("重试判定：尾部多余空白也算已追加",
                flag(store, "alreadyAppendedTail", prefix + "\n" + addition + "  \n\t", addition));
        check("重试判定：新章节不同 → 不视为已追加",
                !flag(store, "alreadyAppendedTail", prefix, addition));
        check("重试判定：相同文本只在中间 → 不视为已追加",
                !flag(store, "alreadyAppendedTail", addition + "\n" + prefix, addition));
        check("重试判定：文件比 payload 短 → 不视为已追加",
                !flag(store, "alreadyAppendedTail", "第二", addition));
        check("重试判定：null 前缀 → 不视为已追加",
                !flag(store, "alreadyAppendedTail", null, addition));
        check("重试判定：空 payload → 不视为已追加",
                !flag(store, "alreadyAppendedTail", prefix, ""));
    }

    /** 重试批次可能“上次已写入的章节 + 这次新增的几章”，只应补上缺的那一段。 */
    static void retryOverlap(Class<?> store) throws Exception {
        String first = chapter("第一章 起", '甲', 120);
        String second = chapter("第二章 承", '乙', 120);
        String third = chapter("第三章 转", '丙', 120);
        // 追更页的拼法：每章 "标题\n正文\n\n"，首尾空行会被 cleanAppendedText 去掉。
        String payload = first + "\n\n" + second + "\n\n" + third;
        String header = "书名：追更\n作者：某人\n\n";

        eq("部分重叠：文件已有前两章 → 只追加第三章",
                Integer.valueOf(first.length() + 2 + second.length()),
                overlap(store, header + first + "\n\n" + second, payload));
        eq("部分重叠：文件尾部空白不影响判定",
                Integer.valueOf(first.length()),
                overlap(store, header + first + "\n\n   \n", payload));
        eq("部分重叠：文件已含整批 → 整批都算已追加",
                Integer.valueOf(payload.length()),
                overlap(store, header + payload, payload));
        eq("部分重叠：另一章内容 → 0",
                Integer.valueOf(0),
                overlap(store, header + chapter("第九章 别", '丁', 120), payload));
        eq("部分重叠：只匹配到章节中间 → 0（不是章节边界）",
                Integer.valueOf(0),
                overlap(store, header + first.substring(0, 90), payload));
        eq("部分重叠：过短的相同片段 → 0（不会吞掉新章节开头）",
                Integer.valueOf(0),
                overlap(store, header + "第一章", payload));
        eq("部分重叠：null 前缀 → 0", Integer.valueOf(0), overlap(store, null, payload));
        eq("部分重叠：空 payload → 0", Integer.valueOf(0), overlap(store, header + first, ""));
    }

    static void fileWriting(Class<?> store) throws Exception {
        File dir = tempDir("qr-append-write");
        String prefix = "书名：追更测试\n作者：某人\n\n第一章 起\n\u3000\u3000旧正文。";
        String addition = "第二章 承\n\n\u3000\u3000新正文。";

        File noNewline = new File(dir, "1-a.txt");
        String hash = (String) call(store, "writeNetworkFile",
                new Class<?>[]{File.class, String.class, String.class, int.class},
                new Object[]{noNewline, prefix, addition, 1_000_000});
        byte[] expected = (prefix + "\n" + addition).getBytes(StandardCharsets.UTF_8);
        byte[] written = Files.readAllBytes(noNewline.toPath());
        check("writeNetworkFile 写入成功并返回 hash", hash != null, String.valueOf(hash));
        check("writeNetworkFile 字节 = 旧前缀原样 + 一个换行 + 新章节（UTF-8）",
                Arrays.equals(expected, written),
                "actual=" + vis(new String(written, StandardCharsets.UTF_8)));
        check("writeNetworkFile 返回的 hash 就是落盘内容的 SHA-256",
                Objects.equals(sha256Hex(expected), hash),
                "expected=" + sha256Hex(expected) + " actual=" + hash);
        check("writeNetworkFile 不重排旧正文（旧前缀逐字节保留）",
                new String(written, StandardCharsets.UTF_8).startsWith(prefix),
                vis(new String(written, StandardCharsets.UTF_8)));

        File alreadyNewline = new File(dir, "1-b.txt");
        String prefixed = prefix + "\n";
        call(store, "writeNetworkFile",
                new Class<?>[]{File.class, String.class, String.class, int.class},
                new Object[]{alreadyNewline, prefixed, addition, 1_000_000});
        eq("writeNetworkFile 旧前缀已以换行结尾时不再补第二个换行",
                prefixed + addition,
                new String(Files.readAllBytes(alreadyNewline.toPath()), StandardCharsets.UTF_8));

        File tooBig = new File(dir, "1-c.txt");
        Object rejected = call(store, "writeNetworkFile",
                new Class<?>[]{File.class, String.class, String.class, int.class},
                new Object[]{tooBig, prefix, addition, expected.length - 1});
        check("writeNetworkFile 超过字节上限 → 返回 null", rejected == null, String.valueOf(rejected));
        check("writeNetworkFile 超过字节上限 → 删掉半成品文件", !tooBig.exists(), "文件仍存在");

        File blocked = new File(dir, "blocked");
        check("构造冲突目标目录", blocked.mkdirs(), "无法建目录");
        Object failed = call(store, "writeNetworkFile",
                new Class<?>[]{File.class, String.class, String.class, int.class},
                new Object[]{blocked, prefix, addition, 1_000_000});
        check("writeNetworkFile 目标不可写 → 返回 null", failed == null, String.valueOf(failed));
        check("writeNetworkFile 失败时不删除/替换已有目标", blocked.isDirectory(), "目标被破坏");

        File second = new File(dir, "1-d.txt");
        String otherHash = (String) call(store, "writeNetworkFile",
                new Class<?>[]{File.class, String.class, String.class, int.class},
                new Object[]{second, prefix, "第三章 转", 1_000_000});
        check("不同章节内容得到不同 hash", otherHash != null && !otherHash.equals(hash),
                String.valueOf(otherHash));
    }

    static void prefixDecoding(Class<?> store) throws Exception {
        File dir = tempDir("qr-append-read");
        String text = "书名：追更测试\n作者：某人\n\n第一章 起\n\u3000\u3000旧正文。\n第二章 承\n\u3000\u3000新正文。";

        File utf8 = new File(dir, "utf8.txt");
        Files.write(utf8.toPath(), text.getBytes(StandardCharsets.UTF_8));
        eq("readNetworkText 读回 UTF-8 原文", text, readText(store, utf8, 1_000_000));

        File bom = new File(dir, "bom.txt");
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 0, withBom, 3, body.length);
        Files.write(bom.toPath(), withBom);
        eq("readNetworkText 剥离 UTF-8 BOM", text, readText(store, bom, 1_000_000));

        File le = new File(dir, "utf16le.txt");
        byte[] leBody = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] leBytes = new byte[leBody.length + 2];
        leBytes[0] = (byte) 0xFF;
        leBytes[1] = (byte) 0xFE;
        System.arraycopy(leBody, 0, leBytes, 2, leBody.length);
        Files.write(le.toPath(), leBytes);
        eq("readNetworkText 读回 UTF-16LE BOM 文本", text, readText(store, le, 1_000_000));

        File gb = new File(dir, "gb.txt");
        Files.write(gb.toPath(), text.getBytes(GB));
        eq("readNetworkText GB18030 回退", text, readText(store, gb, 1_000_000));

        eq("readNetworkText 文件超过上限 → null", null, readText(store, utf8, 8));
        eq("readNetworkText 文件不存在 → null", null,
                readText(store, new File(dir, "missing.txt"), 1_000_000));
    }

    static String readText(Class<?> store, File file, int maxBytes) throws Exception {
        return (String) call(store, "readNetworkText",
                new Class<?>[]{File.class, int.class}, new Object[]{file, maxBytes});
    }

    static void fileNames(Class<?> store) throws Exception {
        check("safeFileName 接受普通文件名", safe(store, "12-abcdef.txt"));
        check("safeFileName 拒绝父目录跳转", !safe(store, "../12.txt"));
        check("safeFileName 拒绝子目录", !safe(store, "sub/12.txt"));
        check("safeFileName 拒绝反斜杠路径", !safe(store, "sub\\12.txt"));
        check("safeFileName 拒绝首尾空白", !safe(store, " 12.txt"));
        check("safeFileName 拒绝空串", !safe(store, ""));
        check("safeFileName 拒绝 null", !safe(store, null));
        check("safeFileName 拒绝 ..", !safe(store, ".."));

        String first = (String) call(store, "newBookFileName", new Class<?>[]{long.class}, new Object[]{7L});
        String second = (String) call(store, "newBookFileName", new Class<?>[]{long.class}, new Object[]{7L});
        check("newBookFileName 以书 id 开头并带 .txt 后缀",
                first != null && first.startsWith("7-") && first.endsWith(".txt"), String.valueOf(first));
        check("newBookFileName 是安全文件名", safe(store, first));
        check("两次调用得到不同文件名（不会覆盖正在用的正文）", !Objects.equals(first, second),
                first + " vs " + second);
        Set<String> names = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            names.add((String) call(store, "newBookFileName", new Class<?>[]{long.class}, new Object[]{1L}));
        }
        eq("200 次命名互不重复", Integer.valueOf(200), Integer.valueOf(names.size()));
    }

    static boolean safe(Class<?> store, String name) throws Exception {
        return Boolean.TRUE.equals(call(store, "safeFileName",
                new Class<?>[]{String.class}, new Object[]{name}));
    }

    static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            hex.append(Character.forDigit((value >> 4) & 0xf, 16));
            hex.append(Character.forDigit(value & 0xf, 16));
        }
        return hex.toString();
    }

    // -------------------------------------------------------------- cleanup

    static void cleanup() {
        if (storeLoader != null) {
            try {
                storeLoader.close();
            } catch (IOException ignored) {
                // Best effort.
            }
        }
        deleteTree(storeWorkDir == null ? null : storeWorkDir.toFile());
        for (File dir : TEMP_DIRS) deleteTree(dir);
    }

    static void deleteTree(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        file.delete();
    }
}
