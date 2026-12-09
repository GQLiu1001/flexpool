package com.flexpool.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.ansi.AnsiColor;
import org.springframework.boot.ansi.AnsiOutput;
import org.springframework.boot.ansi.AnsiStyle;
import org.springframework.boot.info.BuildProperties;

/**
 * 启动 Banner 打印器：在 Spring 容器初始化完成后打印 RABBITTANK / FlexPool 专属启动标识与版本号。
 */
public class FlexPoolBannerPrinter implements InitializingBean {

    private static final String BANNER = """
            ░▒▓████████▓▒░▒▓█▓▒░      ░▒▓████████▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓███████▓▒░ ░▒▓██████▓▒░ ░▒▓██████▓▒░░▒▓█▓▒░
            ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░
            ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░
            ░▒▓██████▓▒░ ░▒▓█▓▒░      ░▒▓██████▓▒░  ░▒▓██████▓▒░░▒▓███████▓▒░░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░
            ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░      ░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░
            ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░      ░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░      ░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░
            ░▒▓█▓▒░      ░▒▓████████▓▒░▒▓████████▓▒░▒▓█▓▒░░▒▓█▓▒░▒▓█▓▒░       ░▒▓██████▓▒░ ░▒▓██████▓▒░░▒▓████████▓▒░
            """;

    private static final String TITLE = ":: FlexPool Dynamic ThreadPool ::";
    private static final int LINE_WIDTH = 105;

    private final String version;

    public FlexPoolBannerPrinter(BuildProperties buildProperties) {
        this.version = (buildProperties != null && buildProperties.getVersion() != null)
                ? buildProperties.getVersion()
                : "";
    }

    @Override
    public void afterPropertiesSet() {
        printBanner();
    }

    public void printBanner() {
        String bannerVersion = !version.isEmpty() ? "(v" + version + ")" : "(dev)";
        int padCount = Math.max(1, LINE_WIDTH - TITLE.length() - bannerVersion.length());
        String padding = " ".repeat(padCount);

        System.out.println(AnsiOutput.toString(
                AnsiColor.CYAN, BANNER,
                AnsiColor.GREEN, TITLE,
                AnsiColor.DEFAULT, padding,
                AnsiStyle.FAINT, bannerVersion,
                AnsiStyle.NORMAL
        ));
    }
}
