package com.ffreader.api.service.scraper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BrowserSessionTest {

    private final WebDriverFactory factory = mock(WebDriverFactory.class);
    private final List<WebDriver> drivers = new ArrayList<>();

    BrowserSessionTest() {
        when(factory.newDriver()).thenAnswer(call -> {
            WebDriver driver = mock(WebDriver.class);
            drivers.add(driver);
            return driver;
        });
    }

    @AfterEach
    void tearDown() {
        BrowserSession.unbind();
    }

    @Test
    void reusesOneBrowserAcrossPages() {
        BrowserSession session = new BrowserSession(factory, 10);

        session.use(driver -> "page 1");
        session.use(driver -> "page 2");
        session.use(driver -> "page 3");

        assertThat(drivers).hasSize(1);
        verify(drivers.getFirst(), never()).quit();
        session.close();
        verify(drivers.getFirst()).quit();
    }

    @Test
    void restartsTheBrowserAfterAFailedPage() {
        BrowserSession session = new BrowserSession(factory, 10);

        assertThatThrownBy(() -> session.use(driver -> {
            throw new IllegalStateException("challenge page");
        })).isInstanceOf(IllegalStateException.class);
        session.use(driver -> "next page");

        assertThat(drivers).hasSize(2);
        verify(drivers.getFirst()).quit();
    }

    @Test
    void restartsTheBrowserAfterItsPageLimit() {
        BrowserSession session = new BrowserSession(factory, 2);

        session.use(driver -> "page 1");
        session.use(driver -> "page 2");
        session.use(driver -> "page 3");

        assertThat(drivers).hasSize(2);
        verify(drivers.getFirst()).quit();
    }

    @Test
    void browsersUseTheBoundSession() {
        BrowserSession session = new BrowserSession(factory, 10).bind();

        Browsers.withDriver(factory, driver -> "page 1");
        Browsers.withDriver(factory, driver -> "page 2");

        assertThat(drivers).hasSize(1);
        session.close();
    }

    @Test
    void withoutASessionEveryLoadHasItsOwnBrowser() {
        Browsers.withDriver(factory, driver -> "page 1");
        Browsers.withDriver(factory, driver -> "page 2");

        assertThat(drivers).hasSize(2);
        drivers.forEach(driver -> verify(driver).quit());
    }
}
