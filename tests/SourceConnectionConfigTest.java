package com.quietreader.app;
import java.nio.file.*;
import org.json.JSONObject;
public final class SourceConnectionConfigTest {
  private static int checks;
  static void ok(boolean value, String label) { checks++; if (!value) throw new AssertionError(label); }
  static JSONObject fixture() throws Exception { return new JSONObject(Files.readString(Path.of("tests/fixtures/example-source.json"))); }
  public static void main(String[] args) throws Exception {
    BookSource baseline = BookSource.fromJson(fixture(), "fixture");
    ok(baseline.charset.equals("auto"), "legacy charset default");
    ok(baseline.loginUrl.isEmpty(), "legacy login default");
    JSONObject json = fixture().put("charset", "gbk").put("loginUrl", "/login.php");
    BookSource source = BookSource.fromJson(json, "fixture");
    ok(source.searchUrl("我").contains("%CE%D2"), "GBK query bytes");
    ok(!source.searchUrl("我&x=1").contains("&x=1"), "query cannot inject parameters");
    BookSource copy = BookSource.fromJson(source.toJson(), "copy");
    ok(copy.charset.equals("GBK") && copy.loginUrl.equals(source.loginUrl), "configuration export roundtrip");
    ok(source.withEnabled(false).charset.equals("GBK"), "enabled copy retains encoding");
    ok(source.withIdentity("config-copy", false).loginUrl.equals(source.loginUrl), "identity copy retains login");
    for (String bad : new String[]{"http://example.org/login", "https://outside.invalid/login", "https://user:pass@example.org/login", "https://example.org:8443/login"}) {
      boolean refused = false;
      try { BookSource.fromJson(fixture().put("loginUrl", bad), "invalid"); } catch (SourceRuleException expected) { refused = true; }
      ok(refused, "reject unsafe login " + bad);
    }
    boolean refused = false;
    try { BookSource.fromJson(fixture().put("charset", "UTF-7"), "invalid"); } catch (SourceRuleException expected) { refused = true; }
    ok(refused, "unsupported encoding rejected");
    ok(BookSource.fromJson(fixture().put("charset", "UTF-8"), "utf").searchUrl("我").contains("%E6%88%91"), "UTF8 query preserved");
    boolean unmappable = false;
    try { source.searchUrl("😀"); } catch (SourceRuleException expected) { unmappable = true; }
    ok(unmappable, "GBK must not silently replace unmappable characters");
    System.out.println("SourceConnectionConfigTest: " + checks + " passed");
  }
}
