package com.quietreader.app;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * TxtBook 的纯 Java 单元测试：解析、编码回退、元数据、前言剥离、书厚曲线。
 * 直接跑：java -cp <out> com.quietreader.app.TxtBookTest [current_book.txt 路径]
 * 无第三方依赖；失败时抛 AssertionError（退出码 1），全部通过时退出码 0。
 */
public final class TxtBookTest {
    static int checks, fails, risks, xfails;
    static final Charset GB = Charset.forName("GB18030");

    static void check(String name, boolean ok) { check(name, ok, ""); }

    static void check(String name, boolean ok, String detail) {
        checks++;
        if (ok) {
            System.out.println("PASS  " + name);
        } else {
            fails++;
            System.out.println("FAIL  " + name + (detail.isEmpty() ? "" : "  <-- " + vis(detail)));
        }
    }

    static void eq(String name, Object expected, Object actual) {
        boolean same = expected == null ? actual == null
                : expected instanceof Float && actual instanceof Float
                ? Float.compare((Float) expected, (Float) actual) == 0
                : expected.equals(actual);
        check(name, same, "expected=[" + vis(String.valueOf(expected)) + "] actual=[" + vis(String.valueOf(actual)) + "]");
    }

    /** 已知风险项：只报告，不计入失败。isBug 为 true 表示当前实现仍带着该问题。 */
    static void risk(String name, boolean isBug, String detail) {
        if (isBug) {
            xfails++;
            System.out.println("XFAIL " + name + "  <-- 已知问题仍在：" + vis(detail));
        } else {
            System.out.println("XPASS " + name + "  <-- 问题已消除");
        }
    }

    static String vis(String s) {
        if (s == null) return "null";
        String r = s.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n")
                .replace("\t", "\\t").replace("\u3000", "[ID]").replace("\uFEFF", "[BOM]")
                .replace("\u0000", "\\0");
        return r.length() <= 90 ? r : r.substring(0, 90) + "...(len=" + r.length() + ")";
    }

    static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** 给字节加 UTF-16 BOM：FF FE = LE，FE FF = BE。 */
    static byte[] utf16(String s, boolean bigEndian) {
        byte[] body = s.getBytes(bigEndian ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE);
        byte[] out = new byte[body.length + 2];
        out[0] = (byte) (bigEndian ? 0xFE : 0xFF);
        out[1] = (byte) (bigEndian ? 0xFF : 0xFE);
        System.arraycopy(body, 0, out, 2, body.length);
        return out;
    }

    static byte[] utf8Bom(String s) {
        byte[] body = utf8(s);
        byte[] out = new byte[body.length + 3];
        out[0] = (byte) 0xEF; out[1] = (byte) 0xBB; out[2] = (byte) 0xBF;
        System.arraycopy(body, 0, out, 3, body.length);
        return out;
    }

    static int readable(TxtBook b) {
        int n = 0;
        for (int i = 0; i < b.text.length(); i++) {
            char c = b.text.charAt(i);
            if (!(Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\uFEFF' || c == '\u200B')) n++;
        }
        return n;
    }

    public static void main(String[] args) throws Exception {
        String fixture = args.length > 0 ? args[0] : "app/src/main/assets/current_book.txt";
        System.out.println("== TxtBookTest ==");
        encoding();
        fileName();
        authorTag();
        preamble(fixture);
        tocRisk();
        longPreambleRisk();
        thickness();
        emptyAndEdge();
        crlfAndNul();
        paragraphAndCount();
        System.out.println("== 结果：检查 " + checks + " 项，失败 " + fails + " 项，已知问题 " + xfails + " 项 ==");
        if (fails > 0) throw new AssertionError(fails + " 项检查失败");
    }

    /** UTF-8（有/无 BOM）、UTF-16LE/BE BOM、GB18030 回退、空输入。 */
    static void encoding() {
        final String plain = "书名：编码测试\n作者：某人\n\n第一章 开端\n\n这是正文。";

        eq("decode UTF-8 无 BOM", plain, TxtBook.decode(utf8(plain)));

        String viaBom = TxtBook.decode(utf8Bom(plain));
        eq("decode UTF-8 有 BOM 内容一致", plain, viaBom);
        check("decode UTF-8 有 BOM 已剥离 BOM", viaBom.indexOf('\uFEFF') < 0, viaBom.substring(0, 1));
        TxtBook bomBook = TxtBook.parse(utf8Bom(plain), "f.txt");
        eq("parse UTF-8 有 BOM 书名", "编码测试", bomBook.title);

        eq("decode UTF-16LE BOM", plain, TxtBook.decode(utf16(plain, false)));
        eq("decode UTF-16BE BOM", plain, TxtBook.decode(utf16(plain, true)));
        TxtBook le = TxtBook.parse(utf16(plain, false), "f.txt");
        eq("parse UTF-16LE 书名", "编码测试", le.title);
        eq("parse UTF-16LE 作者", "某人", le.author);
        check("parse UTF-16LE 正文开头", le.text.startsWith("第一章 开端"), le.text);

        byte[] gbBytes = plain.getBytes(GB);
        boolean notUtf8;
        try {
            StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(gbBytes));
            notUtf8 = false;
        } catch (java.nio.charset.CharacterCodingException e) {
            notUtf8 = true;
        }
        check("GB18030 样本本身不是合法 UTF-8（回退前提成立）", notUtf8, "样本必须是非法 UTF-8 才能触发回退");
        eq("decode GB18030 回退", plain, TxtBook.decode(gbBytes));
        TxtBook gbBook = TxtBook.parse(gbBytes, "gz.txt");
        eq("parse GB18030 书名", "编码测试", gbBook.title);

        eq("decode 空字节数组", "", TxtBook.decode(new byte[0]));
        eq("decode 只有 BOM", "", TxtBook.decode(utf8Bom("")));
        TxtBook bomOnly = TxtBook.parse(utf8Bom(""), "bom.txt");
        eq("parse 只有 BOM 文本为空", "", bomOnly.text);
        eq("parse 只有 BOM readableChars", 0, Integer.valueOf(bomOnly.readableChars));
    }

    /** 文件名回退 "标题 - 作者.txt"，含目录、无分隔符、null。 */
    static void fileName() {
        byte[] body = utf8("第一章\n\n正文内容");
        TxtBook b = TxtBook.parse(body, "不能承受的生命之轻 - 米兰·昆德拉.txt");
        eq("文件名回退 标题", "不能承受的生命之轻", b.title);
        eq("文件名回退 作者", "米兰·昆德拉", b.author);

        TxtBook withPath = TxtBook.parse(body, "C:\\books\\local\\标题甲 - 作者乙.txt");
        eq("文件名回退 去掉目录 标题", "标题甲", withPath.title);
        eq("文件名回退 去掉目录 作者", "作者乙", withPath.author);

        TxtBook plainName = TxtBook.parse(body, "justname.txt");
        eq("文件名无分隔符 标题为文件名词干", "justname", plainName.title);
        eq("文件名无分隔符 作者为未知作者", "未知作者", plainName.author);

        TxtBook noName = TxtBook.parse(body, null);
        eq("文件名为 null 标题兜底", "未命名", noName.title);
        eq("文件名为 null 作者兜底", "未知作者", noName.author);

        TxtBook headWins = TxtBook.parse(utf8("书名：正文里的书名\n作者：正文里的作者\n\n第一章\n正文"), "文件名标题 - 文件名作者.txt");
        eq("正文元数据优先于文件名 标题", "正文里的书名", headWins.title);
        eq("正文元数据优先于文件名 作者", "正文里的作者", headWins.author);
    }

    /** 作者国家/地区标签剥离：[法]、【美】、［英］、(日)、（俄）、〔德〕。 */
    static void authorTag() {
        eq("作者 [法] 标签剥离", "米兰·昆德拉",
                TxtBook.parse(utf8("书名：X\n作者：[法]米兰·昆德拉\n\n第一章\n正文"), "a.txt").author);
        eq("作者 【美】标签剥离", "海明威",
                TxtBook.parse(utf8("书名：X\n作者：【美】海明威\n\n第一章\n正文"), "a.txt").author);
        eq("作者 ［英］全角方括号剥离", "毛姆",
                TxtBook.parse(utf8("书名：X\n作者：［英］毛姆\n\n第一章\n正文"), "a.txt").author);
        eq("作者 (日) 半角圆括号剥离", "夏目漱石",
                TxtBook.parse(utf8("书名：X\n作者：(日)夏目漱石\n\n第一章\n正文"), "a.txt").author);
        eq("作者 （俄）全角圆括号剥离", "托尔斯泰",
                TxtBook.parse(utf8("书名：X\n作者：（俄）托尔斯泰\n\n第一章\n正文"), "a.txt").author);
        eq("作者 〔德〕六角括号剥离", "歌德",
                TxtBook.parse(utf8("书名：X\n作者：〔德〕歌德\n\n第一章\n正文"), "a.txt").author);
        eq("作者无标签时原样保留", "米兰·昆德拉",
                TxtBook.parse(utf8("书名：X\n作者：米兰·昆德拉\n\n第一章\n正文"), "a.txt").author);
        eq("文件名作者标签也剥离", "米兰·昆德拉",
                TxtBook.parse(utf8("第一章\n正文"), "X - [法]米兰·昆德拉.txt").author);
    }

    /** 真实样本书：元数据 + 前言剥离（必须从「第一部 轻与重」开始）+ 行尾归一化 + 字数统计。 */
    static void preamble(String fixturePath) throws Exception {
        Path path = Paths.get(fixturePath);
        if (!Files.isReadable(path)) {
            check("真实样本书可读（app/src/main/assets/current_book.txt）", false, fixturePath);
            return;
        }
        byte[] data = Files.readAllBytes(path);
        TxtBook b = TxtBook.parse(data, "current_book.txt");

        eq("真实样本书 标题", "不能承受的生命之轻", b.title);
        eq("真实样本书 作者", "米兰·昆德拉", b.author);
        check("真实样本书 从「第一部 轻与重」开始（前言已剥离）",
                b.text.startsWith("第一部 轻与重\n"), "实际开头=" + vis(b.text.substring(0, Math.min(60, b.text.length()))));
        check("真实样本书 不再包含书籍信息块", !b.text.contains("书籍信息"), "书籍信息仍在正文中");
        check("真实样本书 不再包含版权信息块", !b.text.contains("版权信息"), "版权信息仍在正文中");
        check("真实样本书 不再包含版权声明行", !b.text.contains("版权所有"), "版权所有行仍在正文中");
        check("真实样本书 章节标题「第一章」保留", b.text.contains("\n第一章\n"), "未找到第一章标题");
        check("真实样本书 标题行未缩进", b.text.charAt(0) == '第', "首字符=" + vis(String.valueOf(b.text.charAt(0))));
        check("真实样本书 正文段落带全角缩进", b.text.contains("\n\u3000\u3000"), "未发现缩进段落");
        check("真实样本书 无 CR 残留", b.text.indexOf('\r') < 0, "正文仍含 \\r");
        eq("真实样本书 readableChars 与正文复算一致", readable(b), Integer.valueOf(b.readableChars));
        check("真实样本书 正文字数规模合理（>10 万）", b.readableChars > 100000, "readableChars=" + b.readableChars);
        check("真实样本书 正文长度规模合理（>10 万）", b.text.length() > 100000, "len=" + b.text.length());
    }

    /** 已知风险一：开头带目录的 TXT 会从目录第一条开始读，而不是从正文第一章开始。 */
    static void tocRisk() {
        String sample = "书名：目录测试\n作者：测试作者\n\n目录\n第一章 开端\n第二章 发展\n\n"
                + "第一章 开端\n\n正文第一段。\n\n第二章 发展\n\n正文第二段。\n";
        TxtBook b = TxtBook.parse(utf8(sample), "目录测试.txt");
        check("带目录样本 元数据解析正常", "目录测试".equals(b.title) && "测试作者".equals(b.author), b.title + "/" + b.author);
        boolean startsAtToc = b.text.startsWith("第一章 开端\n第二章 发展\n");
        boolean hasBody = b.text.contains("正文第一段。");
        check("带目录样本 正文内容未被吞掉", hasBody, "未找到正文第一段");
        risk("开头带目录的 TXT 应从正文第一章开始读，而不是从目录第一条开始", startsAtToc && hasBody,
                "实际开头=" + vis(b.text.substring(0, Math.min(80, b.text.length()))));
    }

    /** 已知风险二：前言超过 HEAD_CHARS(6000) 字符时，章节标题落在扫描窗口外，整段前言会被当成正文。 */
    static void longPreambleRisk() {
        StringBuilder intro = new StringBuilder("书名：长前言测试\n作者：某人\n\n");
        for (int i = 0; i < 400; i++) intro.append("这是很长的前言第").append(i).append("段，用来把正文标题推出扫描窗口。\n\n");
        intro.append("第一章 正文开始\n\n真正的正文。\n");
        TxtBook b = TxtBook.parse(utf8(intro.toString()), "长前言.txt");
        boolean leaked = b.text.contains("这是很长的前言");
        check("长前言样本 正文仍包含真正正文", b.text.contains("真正的正文。"), "正文丢失");
        risk("长前言(>6000 字)应被剥离，正文应从「第一章 正文开始」进入", leaked,
                "前言段落仍出现在正文开头=" + vis(b.text.substring(0, Math.min(60, b.text.length()))));
    }

    /** 书厚曲线：8..34dp 夹取、单调不减、短书增长快、长书饱和。 */
    static void thickness() {
        eq("thickness(0) = 8dp 下界", 8f, TxtBook.thicknessDp(0));
        eq("thickness(-1) 夹到 8dp", 8f, TxtBook.thicknessDp(-1));
        eq("thickness(-999999) 夹到 8dp", 8f, TxtBook.thicknessDp(-999999));
        eq("thickness(Integer.MAX_VALUE) 夹到 34dp 上界", 34f, TxtBook.thicknessDp(Integer.MAX_VALUE));
        check("thickness(1) 略大于下界", TxtBook.thicknessDp(1) > 8f && TxtBook.thicknessDp(1) < 8.01f,
                "thickness(1)=" + TxtBook.thicknessDp(1));
        check("thickness(150000) 约在中段 24dp 附近",
                TxtBook.thicknessDp(150000) > 24f && TxtBook.thicknessDp(150000) < 25f,
                "thickness(150000)=" + TxtBook.thicknessDp(150000));
        check("短书增长快：thickness(10000) 已超过 9dp", TxtBook.thicknessDp(10000) > 9f,
                "thickness(10000)=" + TxtBook.thicknessDp(10000));
        check("长书饱和：thickness(2e6)-thickness(1e6) < 0.1dp",
                TxtBook.thicknessDp(2000000) - TxtBook.thicknessDp(1000000) < 0.1f,
                "差=" + (TxtBook.thicknessDp(2000000) - TxtBook.thicknessDp(1000000) + "dp"));
        boolean monotonic = true, inRange = true;
        float prev = -1f;
        int[] extra = {0, 1, 2, 8, 100, 1000, 5000, 10000, 50000, 150000, 300000, 500000,
                1000000, 2000000, 5000000, 10000000, 100000000, Integer.MAX_VALUE};
        for (int v : extra) {
            float t = TxtBook.thicknessDp(v);
            if (t < prev) monotonic = false;
            if (t < 8f || t > 34f) inRange = false;
            prev = t;
        }
        prev = -1f;
        for (int v = 0; v <= 3000000; v += 5000) {
            float t = TxtBook.thicknessDp(v);
            if (t < prev) monotonic = false;
            if (t < 8f || t > 34f) inRange = false;
            prev = t;
        }
        check("thickness 单调不减", monotonic, "采样点出现下降");
        check("thickness 全部夹在 8..34dp", inRange, "采样点越界");
    }

    /** 空文本、纯空白、超长单行、error 兜底。 */
    static void emptyAndEdge() {
        TxtBook empty = TxtBook.parse(new byte[0], "empty.txt");
        eq("空字节 文本为空", "", empty.text);
        eq("空字节 readableChars=0", 0, Integer.valueOf(empty.readableChars));
        eq("空字节 标题回退文件名", "empty", empty.title);
        eq("空字节 作者兜底", "未知作者", empty.author);

        TxtBook blank = TxtBook.parse(utf8("\r\n \t\u3000\u0000\r\n"), "blank.txt");
        eq("纯空白文本归一化为空", "", blank.text);
        eq("纯空白 readableChars=0", 0, Integer.valueOf(blank.readableChars));

        TxtBook err = TxtBook.error("请确认本地书籍文件可用");
        eq("error() 标题", "未找到书籍", err.title);
        eq("error() 作者为空", "", err.author);
        eq("error() 正文为提示语", "请确认本地书籍文件可用", err.text);
        eq("error() readableChars 统计提示语", 11, Integer.valueOf(err.readableChars));

        StringBuilder longLine = new StringBuilder();
        for (int i = 0; i < 200000; i++) longLine.append('读');
        TxtBook longBook = TxtBook.parse(utf8(longLine.toString()), "long.txt");
        eq("超长单行 不截断（前导缩进+20 万字）", 200002, Integer.valueOf(longBook.text.length()));
        check("超长单行 不插入换行", longBook.text.indexOf('\n') < 0, "出现换行");
        check("超长单行 首尾完整", longBook.text.startsWith("\u3000\u3000读") && longBook.text.endsWith("读"),
                "首=" + vis(longBook.text.substring(0, 5)));
        eq("超长单行 readableChars=200000（缩进不计）", 200000, Integer.valueOf(longBook.readableChars));
    }

    /** CRLF / 孤立 CR 归一化、NUL 清除。 */
    static void crlfAndNul() {
        String crlf = "书名：CRLF测试\r\n作者：某人\r\n\r\n第一章\r\n\r\n正文第一段。\r\n\r\n正文第二段。\r\n";
        TxtBook b = TxtBook.parse(utf8(crlf), "crlf.txt");
        eq("CRLF 归一化后正文", "第一章\n\u3000\u3000正文第一段。\n\u3000\u3000正文第二段。", b.text);
        check("CRLF 归一化后无 CR", b.text.indexOf('\r') < 0, "仍含 \\r");
        eq("CRLF 书名解析", "CRLF测试", b.title);

        TxtBook oldMac = TxtBook.parse(utf8("第一章\r正文甲\r\r正文乙"), "cr.txt");
        eq("孤立 CR 也归一化为换行", "第一章\n\u3000\u3000正文甲\n\u3000\u3000正文乙", oldMac.text);

        TxtBook nul = TxtBook.parse(utf8("第一章\n正文\u0000结束"), "nul.txt");
        eq("NUL 被移除", "第一章\n\u3000\u3000正文结束", nul.text);
        eq("NUL 不计入 readableChars", 7, Integer.valueOf(nul.readableChars));
    }

    /** 段落格式与 readableChars 计数规则。 */
    static void paragraphAndCount() {
        String data = "书名：计数\n作者：某人\n\n第一章\n\n正文甲乙丙丁\n\n正文戊己";
        TxtBook b = TxtBook.parse(utf8(data), "count.txt");
        eq("标题行不加缩进", "第一章\n", b.text.substring(0, 4));
        eq("段落间只用一个换行", "第一章\n\u3000\u3000正文甲乙丙丁\n\u3000\u3000正文戊己", b.text);
        eq("空行被丢弃（仅 2 个分隔换行）", 2, Integer.valueOf(b.text.length() - b.text.replace("\n", "").length()));
        eq("readableChars 手工计数=13（标题 3 + 正文 6 + 正文 4）", 13, Integer.valueOf(b.readableChars));
        eq("readableChars 与正文复算一致", readable(b), Integer.valueOf(b.readableChars));
        check("缩进全角空格不计入 readableChars", b.readableChars < b.text.length(), "缩进被计数了");

        TxtBook direct = new TxtBook("t", "a", "\u3000\u3000\n  \n\t");
        eq("直接构造纯空白文本 readableChars=0", 0, Integer.valueOf(direct.readableChars));
        TxtBook zeroWidth = new TxtBook("t", "a", "a\uFEFFb\u200Bc");
        eq("BOM/零宽空格不计入 readableChars", 3, Integer.valueOf(zeroWidth.readableChars));
    }
}
