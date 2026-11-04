package com.quietreader.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.jsoup.nodes.Element;
import org.jsoup.select.Collector;
import org.jsoup.select.Elements;
import org.jsoup.select.Evaluator;

/**
 * A small, compiled subset of Legado's default HTML rule syntax ({@code class.item@tag.a.0@href}).
 *
 * <p>Reference: LegadoTeam/legado {@code AnalyzeByJSoup.kt} (master 330e606c). Supported grammar:</p>
 * <pre>
 *   rule     = [step "@"]* step            list rule (elements only)
 *            | [step "@"]* terminal        value rule
 *   step     = ("class" | "id" | "tag") "." name ["." index]
 *   index    = 0..9999                     zero-based, non-negative, single
 *   terminal = "text" | attribute name     "href", "src", "data-src", ...
 * </pre>
 *
 * <p>Semantics copied from Legado: every step is evaluated once per element produced by the previous
 * step (starting at the context element), and an index selects within that one parent's matches, not
 * within the combined list. Matches are what jsoup's {@code getElementsByClass / getElementsByTag /
 * Collector(Evaluator.Id)} return for the parent, which includes the parent itself when it matches. An
 * out-of-range index selects nothing. A rule consisting of only a terminal reads the context element
 * itself. {@code text} skips empty text, an attribute skips blank values and repeats; the raw attribute
 * value is returned (no URL resolution here).</p>
 *
 * <p>Deliberate differences: duplicate elements produced by overlapping parents are removed (first
 * occurrence kept), and everything Legado also accepts but this class does not (negative indexes,
 * {@code [..]} / {@code !} / {@code a:b} index forms, {@code text.} / {@code children} steps, bare CSS
 * selectors, {@code ownText}, {@code html}, {@code textNodes}, {@code all}, {@code &&} / {@code ||} /
 * {@code %%}, regex, JS) is rejected at parse time with a message naming the offending part.</p>
 *
 * <p>Persisted form: {@code legado:} followed by the canonical rule text, see {@link #canonical()}.</p>
 */
final class LegadoDefaultRule {

    static final String PREFIX = "legado:";

    private static final int MAX_STEPS = 8;
    private static final int MAX_INDEX = 9999;
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]{0,63}");
    private static final Pattern TERMINAL = Pattern.compile("[A-Za-z_][A-Za-z0-9_:-]{0,31}");
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,4}");

    private enum Kind { CLASS, ID, TAG }

    private static final class Step {
        final Kind kind;
        final String name;
        final int index; // -1: every match

        Step(Kind kind, String name, int index) {
            this.kind = kind;
            this.name = name;
            this.index = index;
        }

        String text() {
            return kind.name().toLowerCase(java.util.Locale.ROOT) + "." + name + (index >= 0 ? "." + index : "");
        }

        Elements matches(Element parent) {
            switch (kind) {
                case CLASS:
                    return parent.getElementsByClass(name);
                case TAG:
                    return parent.getElementsByTag(name);
                default:
                    return Collector.collect(new Evaluator.Id(name), parent);
            }
        }
    }

    private final List<Step> steps;
    private final String terminal; // null: element rule

    private LegadoDefaultRule(List<Step> steps, String terminal) {
        this.steps = steps;
        this.terminal = terminal;
    }

    static boolean isPersisted(String raw) {
        return raw != null && raw.trim().startsWith(PREFIX);
    }

    /**
     * Parses a rule with or without the {@link #PREFIX}.
     *
     * @throws SourceRuleException with a reason (no field label) naming what is unsupported
     */
    static LegadoDefaultRule parse(String raw) throws SourceRuleException {
        String text = raw == null ? "" : raw.trim();
        if (text.startsWith(PREFIX)) text = text.substring(PREFIX.length()).trim();
        if (text.isEmpty()) throw new SourceRuleException("Legado 默认规则为空");
        String[] parts = text.split("@", -1);
        List<Step> steps = new ArrayList<>();
        String terminal = null;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.trim().isEmpty()) {
                throw new SourceRuleException("Legado 默认规则含空步骤（开头、结尾或连续的 @），暂不支持");
            }
            boolean last = i == parts.length - 1;
            Step step = parseStep(part.trim());
            if (step != null) {
                steps.add(step);
            } else if (last) {
                terminal = parseTerminal(part);
            } else {
                throw unsupported(part.trim());
            }
        }
        if (steps.size() > MAX_STEPS) throw new SourceRuleException("Legado 默认规则最多 " + MAX_STEPS + " 个步骤");
        return new LegadoDefaultRule(Collections.unmodifiableList(steps), terminal);
    }

    /** Null when {@code part} does not start like a step (it may then be a terminal). */
    private static Step parseStep(String part) throws SourceRuleException {
        Kind kind;
        if (part.startsWith("class.")) kind = Kind.CLASS;
        else if (part.startsWith("id.")) kind = Kind.ID;
        else if (part.startsWith("tag.")) kind = Kind.TAG;
        else return null;
        String rest = part.substring(part.indexOf('.') + 1);
        if (rest.indexOf('[') >= 0 || rest.indexOf('!') >= 0 || rest.indexOf(':') >= 0 || rest.indexOf(',') >= 0) {
            throw new SourceRuleException("索引区间、[..]、! 排除等写法暂不支持，只支持单个非负索引：" + part);
        }
        String[] pieces = rest.split("\\.", -1);
        if (pieces.length > 2) throw unsupported(part);
        if (!NAME.matcher(pieces[0]).matches()) {
            if (pieces[0].startsWith("-") || DIGITS.matcher(pieces[0]).matches()) {
                throw new SourceRuleException("负数索引或缺少名称暂不支持：" + part);
            }
            throw unsupported(part);
        }
        int index = -1;
        if (pieces.length == 2) {
            if (pieces[1].startsWith("-")) throw new SourceRuleException("负数索引暂不支持：" + part);
            if (!DIGITS.matcher(pieces[1]).matches()) throw unsupported(part);
            index = Integer.parseInt(pieces[1]);
            if (index > MAX_INDEX) throw new SourceRuleException("索引过大（最大 " + MAX_INDEX + "）：" + part);
        }
        return new Step(kind, pieces[0], index);
    }

    private static String parseTerminal(String part) throws SourceRuleException {
        if (!TERMINAL.matcher(part).matches()) throw unsupported(part.trim());
        String lower = part.toLowerCase(java.util.Locale.ROOT);
        if (lower.equals("text")) {
            if (!part.equals("text")) throw unsupported(part);
            return "text";
        }
        if (lower.equals("textnodes") || lower.equals("owntext") || lower.equals("html")
                || lower.equals("all") || lower.equals("outerhtml") || lower.startsWith("abs:")) {
            throw new SourceRuleException(part + " 暂不支持，可用 text、href、src 或具体属性名");
        }
        return part;
    }

    private static SourceRuleException unsupported(String part) {
        return new SourceRuleException("不支持的 Legado 默认规则写法「" + part + "」。本版只支持 class.名称 / id.名称 / "
                + "tag.名称 步骤（可再接 .数字 索引，从 0 开始），以 @ 连接，末尾为 text、href、src 或属性名；"
                + "CSS 选择器、负数索引、区间、正则、text./children 步骤等暂不支持");
    }

    boolean hasTerminal() {
        return terminal != null;
    }

    /** {@code "text"}, an attribute name, or null for an element-only rule. */
    String terminal() {
        return terminal;
    }

    /** Canonical persisted text, always with the {@link #PREFIX}; the terminal is kept explicit. */
    String canonical() {
        StringBuilder out = new StringBuilder(PREFIX);
        boolean first = true;
        for (Step step : steps) {
            if (!first) out.append('@');
            out.append(step.text());
            first = false;
        }
        if (terminal != null) {
            if (!first) out.append('@');
            out.append(terminal);
        }
        return out.toString();
    }

    /** The same steps without the terminal (used for the body rule, where text is implied). */
    LegadoDefaultRule withoutTerminal() {
        return new LegadoDefaultRule(steps, null);
    }

    boolean hasSteps() {
        return !steps.isEmpty();
    }

    /** Elements selected by the steps (terminal ignored). With no steps: the context itself. */
    Elements elements(Element context) {
        Elements current = new Elements();
        if (context == null) return current;
        current.add(context);
        for (Step step : steps) {
            Set<Element> seen = Collections.newSetFromMap(new IdentityHashMap<Element, Boolean>());
            Elements next = new Elements();
            for (Element parent : current) {
                Elements found = step.matches(parent);
                if (step.index >= 0) {
                    if (step.index < found.size() && seen.add(found.get(step.index))) next.add(found.get(step.index));
                } else {
                    for (Element hit : found) if (seen.add(hit)) next.add(hit);
                }
            }
            current = next;
            if (current.isEmpty()) break;
        }
        return current;
    }

    /** Raw terminal values in document order; empty when nothing matches or this is an element rule. */
    List<String> values(Element context) {
        List<String> out = new ArrayList<>();
        if (terminal == null) return out;
        for (Element element : elements(context)) {
            if (terminal.equals("text")) {
                String text = element.text();
                if (!text.isEmpty()) out.add(text);
            } else {
                String value = element.attr(terminal);
                if (value.trim().isEmpty() || out.contains(value)) continue;
                out.add(value);
            }
        }
        return out;
    }
}
