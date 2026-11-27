package com.ffreader.api.service.scraper;

import lombok.extern.slf4j.Slf4j;
import org.openqa.selenium.WebDriver;

import java.util.function.Function;

/**
 * One browser kept open across page loads, so a worker that loads hundreds of pages starts Chrome
 * once instead of once per page, and keeps the site's cookies between them. It is restarted after a
 * failed page, which may have left it on an error or challenge page, and after a number of pages,
 * so its memory doesn't keep growing.
 *
 * <p>Not thread-safe: each worker thread owns its own session. While one is bound to the current
 * thread, {@link Browsers#withDriver} uses it.
 */
@Slf4j
public final class BrowserSession implements AutoCloseable {

    private static final ThreadLocal<BrowserSession> CURRENT = new ThreadLocal<>();

    private final WebDriverFactory factory;
    private final int maxPages;
    private WebDriver driver;
    private int pages;

    public BrowserSession(WebDriverFactory factory, int maxPages) {
        this.factory = factory;
        this.maxPages = Math.max(1, maxPages);
    }

    /** The session bound to this thread, or null. */
    public static BrowserSession current() {
        return CURRENT.get();
    }

    /** Makes {@link Browsers#withDriver} on this thread use the session until {@link #unbind}. */
    public BrowserSession bind() {
        CURRENT.set(this);
        return this;
    }

    public static void unbind() {
        CURRENT.remove();
    }

    /** Loads with the session's browser; a failure closes it, so the next load starts afresh. */
    public <T> T use(Function<WebDriver, T> work) {
        if (driver != null && pages >= maxPages) {
            close();
        }
        if (driver == null) {
            driver = factory.newDriver();
            pages = 0;
        }
        pages++;
        try {
            return work.apply(driver);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    /** Closes the browser, if one is open; the next {@link #use} opens another. */
    @Override
    public void close() {
        if (driver == null) {
            return;
        }
        try {
            driver.quit();
        } catch (Exception e) {
            log.warn("Could not close browser: {}", e.getMessage());
        } finally {
            driver = null;
            pages = 0;
        }
    }
}
