package com.suiji.note;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 正文里的网址识别。
 *
 * 字符集必须写成显式 ASCII：Android 的 java.util.regex 是 ICU 实现，{@code \w}
 * 默认 Unicode-aware，会把「https://a.xyz进行渗透测试」里的中文一并算进链接；
 * 写成 A-Za-z0-9 之后，链接到 .xyz 就停住，后面的中文不再被吞。
 */
final class Links {

    /** 一条链接在正文里的位置与实际跳转地址。 */
    static final class Link {
        final int start;
        final int end;
        final String url;

        Link(int start, int end, String url) {
            this.start = start;
            this.end = end;
            this.url = url;
        }
    }

    private static final Pattern URL = Pattern.compile(
            "(?:https?://|www\\.)[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+",
            Pattern.CASE_INSENSITIVE);

    /** 链接尾部这些字符不算链接（中文句读、括号、引号等）。 */
    private static final String TRAILING = ".,;:!?，。；：！？、）)】」』”’\"'>";

    /** 太短的匹配基本是误判（例如 "www." 后面没内容）。 */
    private static final int MIN_LENGTH = 5;

    private Links() {
    }

    /** 找出 text 里所有网址，已去掉尾部标点与全角字符。 */
    static List<Link> find(String text) {
        List<Link> out = new ArrayList<>();
        Matcher m = URL.matcher(text);
        while (m.find()) {
            int s = m.start();
            int e = m.end();
            while (e > s && TRAILING.indexOf(text.charAt(e - 1)) >= 0) e--;
            // 正则已经限制成 ASCII，这里防的是以后有人改宽字符集
            while (e > s && text.charAt(e - 1) > 0x7E) e--;
            if (e - s < MIN_LENGTH) continue;
            String raw = text.substring(s, e);
            out.add(new Link(s, e, raw.startsWith("http") ? raw : "http://" + raw));
        }
        return out;
    }
}
