package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.task.TaskService;
import com.vid2note.task.VideoTask;
import com.vladsch.flexmark.html.HtmlRenderer;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.data.MutableDataSet;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Base64;

/**
 * 字幕 PDF 矢量生成（批量打包用，替代前端 html2canvas 栅格化）：
 * 前端把已排版的总结数据（句子/时间戳/说话人/译文/笔记 Markdown，与播放器导出预览同口径）作为 payload 发来，
 * 本服务组装为 HTML + 内嵌 Noto Sans SC 中文字体经 openhtmltopdf 渲染为矢量 PDF——
 * 文字可选中、缩放不糊、体积远小于逐页位图。分页由库按 CSS 自动完成（封面页后强制分页）。
 * 封面：从任务登记的平台封面拉取（跨域图由服务端带 Referer 拉取后内嵌 base64，与 cover-proxy 同口径）。
 */
@Service
public class SummaryPdfService {

    private static final Logger log = LoggerFactory.getLogger(SummaryPdfService.class);

    /** 说话人徽标 8 色循环（与前端 utils/speaker.ts PALETTE 同口径） */
    private static final String[][] SPK_PALETTE = {
            {"rgba(64, 158, 255, 0.14)", "#409eff"},
            {"rgba(103, 194, 58, 0.16)", "#529b2e"},
            {"rgba(230, 162, 60, 0.18)", "#b88230"},
            {"rgba(245, 108, 108, 0.16)", "#e25c5c"},
            {"rgba(140, 130, 255, 0.16)", "#8c82ff"},
            {"rgba(0, 190, 180, 0.16)", "#0a9e96"},
            {"rgba(255, 120, 180, 0.15)", "#e0679f"},
            {"rgba(160, 170, 70, 0.2)", "#8a9330"},
    };

    private final TaskService taskService;

    public SummaryPdfService(TaskService taskService) {
        this.taskService = taskService;
    }

    /** 生成字幕 PDF（payload 由前端 ExportPdfDialog.buildPdfPayload 按导出预览同口径组装） */
    public byte[] generate(LoginUser user, long id, JsonNode payload) {
        VideoTask task = taskService.ownedTask(user, id);
        JsonNode opts = payload.path("options");
        int mainSize = clamp(opts.path("mainSize").asInt(14), 8, 26);
        int subSize = clamp(opts.path("subSize").asInt(12), 8, 22);
        int lineGap = clamp(opts.path("lineGap").asInt(10), 2, 30);
        boolean showNo = opts.path("showNo").asBoolean(true);
        boolean showTime = opts.path("showTime").asBoolean(true);
        boolean showSpk = opts.path("showSpk").asBoolean(false);
        String title = payload.path("title").asText("视频笔记");
        String sourceUrl = payload.path("sourceUrl").asText("");

        StringBuilder body = new StringBuilder();
        // 封面页（与前端导出预览同构：封面图 + 标题 + 来源，封面页后强制分页）
        String coverImg = fetchCoverBase64(task);
        body.append("<div class=\"cover\">");
        if (coverImg != null) {
            body.append("<img src=\"").append(coverImg).append("\"/>");
        }
        body.append("<h1>").append(escape(title)).append("</h1>");
        if (!sourceUrl.isBlank()) {
            body.append("<div class=\"src\">视频来源：").append(escape(sourceUrl)).append("</div>");
        }
        body.append("</div>");

        // 正文条目（顺序=前端导出预览渲染顺序）
        for (JsonNode it : payload.path("items")) {
            String type = it.path("type").asText();
            if ("sent".equals(type)) {
                StringBuilder line = new StringBuilder();
                line.append("<div class=\"line\"><div class=\"main\">");
                if (showNo) {
                    line.append("<span class=\"no\">").append(it.path("no").asInt()).append(".</span>");
                }
                if (showTime) {
                    String time = it.path("time").asText("");
                    if (!time.isBlank()) {
                        line.append("<span class=\"time\">").append(escape(time)).append("</span>");
                    }
                }
                if (showSpk && it.has("spk")) {
                    int spk = it.path("spk").asInt();
                    String[] c = SPK_PALETTE[Math.floorMod(spk, SPK_PALETTE.length)];
                    line.append("<span class=\"spk\" style=\"color:").append(c[1]).append(";background:").append(c[0])
                            .append("\">说话人").append(spk + 1).append("</span>");
                }
                line.append("<span>").append(escape(it.path("text").asText())).append("</span>");
                line.append("</div>");
                String sec = it.path("sec").asText("");
                if (!sec.isBlank()) {
                    line.append("<div class=\"sec\">").append(escape(sec)).append("</div>");
                }
                line.append("</div>");
                body.append(line);
            } else if ("note".equals(type)) {
                String md = it.path("md").asText();
                if (!md.isBlank()) {
                    body.append("<div class=\"note\">").append(markdownToXml(md)).append("</div>");
                }
            }
        }

        String html = template(title, mainSize, subSize, lineGap, body.toString());
        try {
            return render(html);
        } catch (Exception e) {
            log.error("字幕 PDF 生成失败: taskId={}", id, e);
            throw new BizException("字幕 PDF 生成失败：" + e.getClass().getSimpleName());
        }
    }

    /** Markdown → XML 安全的 HTML（GFM 表格/删除线与前端渲染器同族），供 openhtmltopdf 解析 */
    private String markdownToXml(String md) {
        Parser parser = Parser.builder().build();
        HtmlRenderer renderer = HtmlRenderer.builder().build();
        String html = renderer.render(parser.parse(md));
        Document doc = Jsoup.parseBodyFragment(html);
        doc.outputSettings().syntax(Document.OutputSettings.Syntax.xml).charset("UTF-8");
        return doc.body().html();
    }

    /** A4 模板：@page 控制页边距，正文由库自动分页；封面页后强制分页 */
    private String template(String title, int mainSize, int subSize, int lineGap, String body) {
        return "<html><head><meta charset=\"utf-8\"/><title>" + escape(title) + "</title><style>\n"
                + "@page { size: A4; margin: 40px 46px; }\n"
                + "body { margin: 0; font-family: 'PDFSans'; color: #1f2329; font-size: " + mainSize + "px; }\n"
                + ".cover { text-align: center; border-bottom: 1px solid #ebeef5; padding-bottom: 14px; margin-bottom: 20px; }\n"
                + ".cover img { max-height: 160px; max-width: 70%; border-radius: 8px; }\n"
                + ".cover h1 { font-size: 20px; margin: 12px 0 6px; }\n"
                + ".src { font-size: 12px; color: #8b93a5; word-break: break-all; }\n"
                + ".line { break-inside: avoid; margin-bottom: " + lineGap + "px; }\n"
                + ".main { line-height: 1.6; }\n"
                + ".no { color: #3b82f6; font-weight: bold; margin-right: 6px; }\n"
                + ".time { color: #8b93a5; font-size: 0.82em; margin-right: 8px; }\n"
                + ".spk { font-size: 0.72em; line-height: 1; padding: 2px 6px; border-radius: 5px; font-weight: bold; margin-right: 6px; }\n"
                + ".sec { color: #6b7280; font-size: " + subSize + "px; line-height: 1.6; }\n"
                + ".note { color: #595f6e; font-size: " + subSize + "px; line-height: 1.6; padding-left: 22px; margin-bottom: " + lineGap + "px; }\n"
                + ".note p { margin: 0 0 4px; }\n"
                + ".note h1, .note h2, .note h3, .note h4 { font-size: 1em; font-weight: bold; color: #1f2329; margin: 9px 0 4px; padding-bottom: 3px; border-bottom: 1px solid #ebeef5; }\n"
                + ".note ul, .note ol { margin: 2px 0 6px; padding-left: 18px; }\n"
                + ".note li { margin: 2px 0; }\n"
                + ".note blockquote { margin: 4px 0; padding: 2px 8px; border-left: 2px solid #93b4f5; color: #6b7280; }\n"
                + ".note code { background: #f2f4f7; border: 1px solid #e4e7ed; padding: 0 4px; border-radius: 3px; font-size: 0.9em; }\n"
                + ".note pre { margin: 4px 0; padding: 5px 8px; border-radius: 4px; background: #f5f7fa; white-space: pre-wrap; }\n"
                + ".note pre code { background: none; border: none; padding: 0; }\n"
                + ".note a { color: #3b82f6; text-decoration: none; }\n"
                + ".note img { max-width: 100%; }\n"
                + ".note hr { border: none; border-top: 1px solid #ebeef5; margin: 6px 0; }\n"
                + ".note table { border-collapse: collapse; margin: 4px 0 6px; width: 100%; font-size: 0.92em; }\n"
                + ".note th, .note td { border: 1px solid #d5d9e0; padding: 3px 8px; text-align: left; }\n"
                + ".note th { background: #f2f4f7; font-weight: bold; }\n"
                + "</style></head><body>" + body + "</body></html>";
    }

    /** openhtmltopdf 渲染（内嵌中文字体 Regular/Bold 双字重，子集化嵌入） */
    private byte[] render(String html) throws Exception {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            builder.useFont(() -> getClass().getResourceAsStream("/fonts/NotoSansSC-Regular.ttf"), "PDFSans");
            builder.useFont(() -> getClass().getResourceAsStream("/fonts/NotoSansSC-Bold.ttf"), "PDFSans", 700,
                    com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder.FontStyle.NORMAL, true);
            builder.withHtmlContent(html, null);
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        }
    }

    /** 平台封面拉取为 base64 data URI（带平台 Referer 过防盗链；失败返回 null，PDF 无封面不报错） */
    private String fetchCoverBase64(VideoTask task) {
        String url = task.getCoverUrl();
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(url.trim()).toURL().openConnection();
            String referer = switch (task.getPlatform() == null ? "" : task.getPlatform()) {
                case "bilibili" -> "https://www.bilibili.com/";
                case "douyin" -> "https://www.douyin.com/";
                case "xhs" -> "https://www.xiaohongshu.com/";
                case "youtube" -> "https://www.youtube.com/";
                case "wechat_finder" -> "https://channels.weixin.qq.com/";
                // 精选平台（2026-11-09 双层支持模型）；generic 不发 Referer
                case "weibo" -> "https://weibo.com/";
                case "toutiao" -> "https://www.toutiao.com/";
                case "tiktok" -> "https://www.tiktok.com/";
                case "vimeo" -> "https://vimeo.com/";
                case "twitch" -> "https://www.twitch.tv/";
                case "twitter" -> "https://x.com/";
                case "instagram" -> "https://www.instagram.com/";
                case "facebook" -> "https://www.facebook.com/";
                default -> "";
            };
            if (!referer.isEmpty()) {
                conn.setRequestProperty("Referer", referer);
            }
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            if (conn.getResponseCode() != 200) {
                return null;
            }
            String ct = conn.getContentType();
            if (ct == null || !ct.startsWith("image/")) {
                return null;
            }
            try (InputStream in = conn.getInputStream()) {
                byte[] bytes = in.readAllBytes();
                if (bytes.length == 0 || bytes.length > 10L * 1024 * 1024) {
                    return null;
                }
                String mime = ct.split(";")[0].strip();
                return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
            }
        } catch (Exception e) {
            log.warn("封面拉取失败（PDF 不带封面）: taskId={}, {}", task.getId(), e.getMessage());
            return null;
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
