package com.ffreader.api.service.scraper;

import lombok.extern.slf4j.Slf4j;
import org.openqa.selenium.WebDriver;

import java.util.function.Function;

@Slf4j
public final class Browsers {

    private Browsers() {
    }

    /** Runs one page load in its own browser, which is always closed afterwards. */
    public static <T> T withDriver(WebDriverFactory factory, Function<WebDriver, T> work) {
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
