// Offline contract tests for WebView signaling. All HTTP responses are fixtures.
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const body = readFileSync(new URL("../app/src/main/assets/Signal.js", import.meta.url), "utf8");
const run = new (async () => {}).constructor(
    "action", "target", "callID", "offer", "location", "window", "fetch", body
);
const target = { workspace: "workspace", id: "dot" };
const window = {};
window.top = window;
function fixture(options = {}) {
    const paths = [];
    const fetch = async (path, settings) => {
        paths.push(path);
        assert.equal(settings.mode, "same-origin");
        assert.equal(settings.redirect, "error");
        assert.equal(settings.credentials, "same-origin");
        if (path === "/api/auth/session") {
            return Response.json(options.auth ?? { account: { id: "workspace" }, accessToken: "fixture" });
        }
        assert.equal(settings.headers.Authorization, "Bearer fixture");
        assert.equal(settings.headers["ChatGPT-Account-Id"], "workspace");
        if (settings.method === "POST" && path.endsWith("/calls")) {
            assert.deepEqual(JSON.parse(settings.body), { sdp: "offer" });
        }
        return options.response;
    };
    const send = (action, dot = target, id = "rtc_test") =>
        run(action, dot, id, "offer", { origin: options.origin ?? "https://chatgpt.com" }, window, fetch);
    return { paths, send };
}

test("does not act outside ChatGPT or when signed out", async () => {
    const other = fixture({ origin: "https://chatgpt.com.example.org" });
    assert.equal((await other.send("list")).error, "login");
    assert.deepEqual(other.paths, []);
    assert.equal((await fixture({ auth: {} }).send("list")).error, "login");
});

test("only passes selected metadata to Android", async () => {
    const item = { id: "dot", display_name: "Test", active_root_thread_id: "thread", secret: "hidden" };
    const { send } = fixture({ response: Response.json({ items: [item, { ...item, id: ".." }] }) });
    assert.deepEqual(await send("list"), { dots: [{ ...target, thread: "thread", name: "Test" }] });
});

test("rejects changed workspace and invalid paths before allocation", async () => {
    const { paths, send } = fixture();
    assert.equal((await send("create", { ...target, workspace: "other" })).error, "changed");
    assert.equal((await send("create", { ...target, id: ".." })).error, "format");
    assert.equal((await send("stop", target, "rtc_123/other")).error, "format");
    assert.ok(paths.every(path => path === "/api/auth/session"));
});

test("create, attach and idempotent stop never follow Location", async () => {
    const first = fixture({ response: new Response("v=0", {
        headers: { Location: "https://example.org/calls/rtc_test?x=1" }
    }) });
    assert.deepEqual(await first.send("create"), { id: "rtc_test", answer: "v=0" });
    assert.equal(first.paths.at(-1), "/backend-api/tbo/dot/voice/calls");
    const second = fixture({ response: new Response(null) });
    assert.deepEqual(await second.send("attach"), { ok: true });
    assert.equal(second.paths.at(-1), "/backend-api/tbo/dot/voice/calls/rtc_test/attach");
    const final = fixture({ response: new Response(null, { status: 410 }) });
    assert.deepEqual(await final.send("stop"), { ok: true });
    assert.equal(final.paths.at(-1), "/backend-api/tbo/dot/voice/calls/rtc_test/stop");
});

test("reports missing call id, preserves usable id, omits error body", async () => {
    const bad = fixture({ response: new Response("private") });
    assert.equal((await bad.send("create")).error, "unknownCall");
    const partial = fixture({ response: new Response("private", { headers: { Location: "/rtc_test" } }) });
    assert.deepEqual(await partial.send("create"), { id: "rtc_test", answer: "" });
    const denied = fixture({ response: new Response("private", { status: 403 }) });
    assert.deepEqual(await denied.send("create"), { error: "http", status: 403 });
});

test("a suspended session check cannot post a late hangup after its deadline", async () => {
    const clock = { now: () => 100 };
    const invoke = new (async () => {}).constructor(
        "action", "target", "callID", "location", "window", "fetch", "Date", body
    );
    const paths = [];
    const answer = await invoke("stop", target, "rtc_old", { origin: "https://chatgpt.com" }, window, async path => {
        paths.push(path);
        clock.now = () => 8100;
        return Response.json({ account: { id: "workspace" }, accessToken: "fixture" });
    }, clock);
    assert.deepEqual(paths, ["/api/auth/session"]);
    assert.deepEqual(answer, { error: "network" });
});

test("only 409 from the specific stop request is a stop conflict", async () => {
    for (const action of ["stop", "create", "attach", "list"]) {
        const mock = fixture({ response: new Response("private detail", { status: 409 }) });
        assert.deepEqual(await mock.send(action), { error: action === "stop" ? "stopConflict" : "http", status: 409 });
        assert.equal(mock.paths.length, 2);
    }
    const authConflict = await run("stop", target, "rtc_test", "", {origin:"https://chatgpt.com"}, window,
        async () => new Response("private", {status:409}));
    assert.deepEqual(authConflict, { error: "http", status:409 });
});
