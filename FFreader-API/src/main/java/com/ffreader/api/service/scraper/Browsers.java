package com.ffreader.api.service.scraper;

import lombok.extern.slf4j.Slf4j;
import org.openqa.selenium.WebDriver;

import java.util.function.Function;

@Slf4j
public final class Browsers {

    private Browsers() {
    }

    /**
     * Runs one page load. On a thread with a {@link BrowserSession} bound, such as a scrape worker,
     * the session's browser is reused; otherwise the load gets its own browser, closed afterwards.
     */
    public static <T> T withDriver(WebDriverFactory factory, Function<WebDriver, T> work) {
        BrowserSession session = BrowserSession.current();
        if (session != null) {
            return session.use(work);
        }
        WebDriver driver = factory.newDriver();
        try {
            return work.apply(driver);
        } finally {
            try {
                driver.quit();
            } catch (Exception e) {
                log.warn("Could not close browser: {}", e.getMessage());
            }
        }
    }
}
