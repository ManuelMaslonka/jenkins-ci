package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.jcef.JBCefBrowser;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefRequestHandlerAdapter;
import org.cef.handler.CefResourceRequestHandler;
import org.cef.handler.CefResourceRequestHandlerAdapter;
import org.cef.misc.BoolRef;
import org.cef.network.CefRequest;

/** Any page of Jenkins, logged in with the API token. Covers everything the tool window has no view of its own for. */
final class WebPanel extends SimpleToolWindowPanel implements Disposable {
    WebPanel(JenkinsClient client, String url) {
        super(false, true);
        JBCefBrowser browser = new JBCefBrowser();
        Disposer.register(this, browser);
        CefBrowser cef = browser.getCefBrowser();
        CefResourceRequestHandler login = new CefResourceRequestHandlerAdapter() {
            @Override
            public boolean onBeforeResourceLoad(CefBrowser browser, CefFrame frame, CefRequest request) {
                if (client.owns(request.getURL())) request.setHeaderByName("Authorization", client.authorization, true);
                return false;
            }
        };
        browser.getJBCefClient().addRequestHandler(new CefRequestHandlerAdapter() {
            @Override
            public CefResourceRequestHandler getResourceRequestHandler(
                CefBrowser browser, CefFrame frame, CefRequest request, boolean isNavigation, boolean isDownload,
                String requestInitiator, BoolRef disableDefaultHandling
            ) {
                return client.owns(request.getURL()) ? login : null;
            }
        }, cef);
        browser.getJBCefClient().addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
            /** Links that want a new window stay in this tab, where the login works. */
            @Override
            public boolean onBeforePopup(CefBrowser browser, CefFrame frame, String targetUrl, String targetFrameName) {
                browser.loadURL(targetUrl);
                return true;
            }
        }, cef);
        setToolbar(Ui.toolbar(this, false, new DefaultActionGroup(
            Ui.action("Back", AllIcons.Actions.Back, cef::canGoBack, cef::goBack),
            Ui.action("Forward", AllIcons.Actions.Forward, cef::canGoForward, cef::goForward),
            Ui.action("Reload", AllIcons.Actions.Refresh, () -> true, cef::reload),
            Ui.action("Open in External Browser", AllIcons.General.Web, () -> true, () -> {
                String shown = cef.getURL();
                BrowserUtil.browse(shown == null || shown.isEmpty() ? url : shown);
            })
        )));
        setContent(browser.getComponent());
        browser.loadURL(url);
    }

    @Override
    public void dispose() {}
}
