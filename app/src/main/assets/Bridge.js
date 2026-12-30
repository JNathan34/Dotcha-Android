// Injected at document start in a named AndroidX WebKit execution world.
// No evaluateJavascript, addJavascriptInterface, arbitrary URL, credential or HTML bridge.
(() => {
    "use strict";
    if (window !== window.top || location.origin !== "https://chatgpt.com") return;
    const channel = globalThis.DotchaPort;
    if (!channel) return;
    const signal = async (action, target, callID, offer) => {
        /*SIGNAL*/
    };
    const visual = async (action, target, operation, payload) => {
        /*VISUAL*/
    };
    const out = (id, result) => channel.postMessage(JSON.stringify({ id, result }));
    channel.onmessage = async event => {
        let id = "";
        try {
            const request = JSON.parse(event.data);
            if (!/^[a-f0-9-]{36}$/.test(request.id)) return;
            id = request.id;
            const { type, action, target, callID, offer, operation, payload } = request;
            // A local round trip checks that the isolated document is running before
            // any dial. It must never touch the session, the camera or the network.
            if (type === "probe" && action === "ready") return out(id, {ok:true});
            const result = type === "signal" ? await signal(action, target, callID, offer)
                : type === "visual" ? await visual(action, target, operation, payload)
                : { error: "format" };
            out(id, result);
        } catch {
            if (id) out(id, {error: "network"});
        }
    };
    const ready = () => channel.postMessage('{"ready":true}');
    ready();
    document.addEventListener("DOMContentLoaded", ready, { once: true });
    window.addEventListener("load", ready, { once: true });
    window.addEventListener("pageshow", ready);
    setTimeout(ready, 1200);
})();
