package cn.iocoder.yudao.module.kb.content;

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.markdown.MarkdownRenderer;
import org.jsoup.Jsoup;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;


public final class KbMarkdown {

    private static final List<org.commonmark.Extension> EXTENSIONS =
            List.of(TablesExtension.create(), StrikethroughExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
    private static final HtmlRenderer HTML = HtmlRenderer.builder().extensions(EXTENSIONS)
            .escapeHtml(true).sanitizeUrls(true).build();
    private static final MarkdownRenderer MARKDOWN = MarkdownRenderer.builder().extensions(EXTENSIONS).build();

    private KbMarkdown() {
    }

    public static String text(String markdown) {
        return markdown == null ? "" : Jsoup.parse(HTML.render(PARSER.parse(markdown))).text();
    }

    public static void validate(String markdown, Consumer<String> visitor) {
        if (markdown == null) return;
        PARSER.parse(markdown).accept(new AbstractVisitor() {
            @Override
            public void visit(Image image) {
                visitor.accept(image.getDestination());
            }

            @Override
            public void visit(HtmlBlock block) {
                throw invalidParamException("正文不支持 HTML 标签，请使用 Markdown 语法");
            }

            @Override
            public void visit(HtmlInline inline) {
                throw invalidParamException("正文不支持 HTML 标签，请使用 Markdown 语法");
            }
        });
    }

    public static String rewriteImages(String markdown, UnaryOperator<String> rewrite) {
        var parsed = PARSER.parse(markdown);
        var images = new java.util.ArrayList<Image>();
        parsed.accept(new AbstractVisitor() {
            @Override
            public void visit(Image image) {
                images.add(image);
            }
        });
        if (images.isEmpty()) return markdown;
        for (Image image : images) {
            String target = rewrite.apply(image.getDestination());
            if (target == null) image.unlink();
            else image.setDestination(target);
        }
        return MARKDOWN.render(parsed);
    }

    public static UUID privateImageId(String destination) {
        try {
            if (!destination.startsWith("kb:")) throw new IllegalArgumentException();
            return UUID.fromString(destination.substring(3));
        } catch (IllegalArgumentException invalid) {
            throw invalidParamException("请从知识库编辑器上传正文图片");
        }
    }
}
