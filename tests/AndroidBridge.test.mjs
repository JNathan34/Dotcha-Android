// Exercise the same composed bridge that DotBrowser installs in the private world.
// This VM has no network. All requests go through the explicit fixture below.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";
import { randomUUID } from "node:crypto";

const script = name => readFileSync(new URL("../app/src/main/assets/" + name + ".js", import.meta.url), "utf8");
const source = script("Bridge")
    .replace("/*SIGNAL*/", () => script("Signal"))
    .replace("/*VISUAL*/", () => script("Visual"));
const target = { workspace: "local-workspace", id: "local-dot", thread: "local-thread" };
const sample = { id: target.id, display_name: "Sample", active_root_thread_id: target.thread, messaging_room_id: "room" };

function fakePage({ main = true, origin = "https://chatgpt.com", port = true, respond } = {}) {
    const calls = [];
    const messages = [];
    const lifecycle = new Map();
    const timeouts = [];
    const channel = { postMessage: data => messages.push(JSON.parse(data)) };
    const document = { addEventListener: (key, fn) => lifecycle.set(key, fn) };
    const window = { ...document };
    window.top = main ? window : {};
    const context = {
        location: { origin }, document, window, DotchaPort: port ? channel : null,
        AbortSignal, AbortController, Response, FormData, Headers, Blob, atob, btoa, performance,
        setTimeout: (fn, ms) => { timeouts.push({fn, ms}); return timeouts.length; },
        clearTimeout: () => {},
        fetch: async (path, options) => {
            calls.push({ path, mode: options.mode, credentials: options.credentials, redirect: options.redirect });
            if (path === "/api/auth/session") {
                return Response.json({account: {id: target.workspace}, accessToken: "NEVER_RETURN_THE_TOKEN"});
            }
            if (respond) return respond(path, options);
            return Response.json({items: [{...sample, personalContent: "NEVER_RETURN_THIS_CONTENT"}]});
        }
    };
    runInNewContext(source, context);
    const send = async (request, id = randomUUID()) => {
        await channel.onmessage({ data: JSON.stringify({ id, target, ...request }) });
        return messages.find(x => x.id === id);
    };
    return {channel, send, messages, calls, lifecycle, timeouts};
}

test("Android bridge ignores foreign origins, subframes and missing WebKit channels", () => {
    for (const option of [{ main: false }, { origin: "https://auth.openai.com" },
            { origin: "http://chatgpt.com" }, { origin: "https://chatgpt.com.example.org" }, { port: false }]) {
        const {messages, calls, channel} = fakePage(option);
        assert.equal(channel.onmessage, undefined);
        assert.deepEqual(messages, []);
        assert.deepEqual(calls, []);
    }
});

test("readiness is repeated when the page becomes visible, without making a call or request", () => {
    const {messages, lifecycle, timeouts, calls} = fakePage();
    assert.deepEqual(messages, [{ready:true}]);
    lifecycle.get("DOMContentLoaded")();
    lifecycle.get("load")();
    lifecycle.get("pageshow")();
    timeouts[0].fn();
    assert.equal(messages.length, 5);
    assert.ok(messages.every(x => x.ready === true));
    assert.deepEqual(calls, []);
});

test("a repeated call readiness probe never allocates, reads the session or stops a call", async () => {
    const {send, calls} = fakePage();
    for (let i = 0; i < 3; i++) {
        const id = randomUUID();
        assert.deepEqual(await send({type:"probe", action:"ready"}, id), {id,result:{ok:true}});
    }
    assert.equal((await send({type:"probe", action:"create"})).result.error, "format");
    assert.deepEqual(calls, []);
});

test("only explicit list returns Dot identifiers and a name, with the correct request ID", async () => {
    const {send, calls, messages} = fakePage();
    const id = randomUUID();
    assert.deepEqual(await send({type:"signal", action:"list"}, id),
        {id, result:{dots:[{...target, name:"Sample"}]}});
    assert.equal(calls.length, 2);
    assert.ok(calls.every(x => x.mode === "same-origin" && x.credentials === "same-origin" && x.redirect === "error"));
    assert.doesNotMatch(JSON.stringify(messages), /NEVER_RETURN|Authorization|accessToken|personalContent/);
});

test("corrupt input and unsupported commands cannot initiate an HTTP request", async () => {
    const {send, channel, messages, calls} = fakePage();
    await channel.onmessage({data: "invalid"});
    assert.equal(await send({type:"signal", action:"create"}, "not-a-uuid"), undefined);
    assert.equal(messages.length, 1);
    assert.equal((await send({type:"external", action:"open"})).result.error, "format");
    assert.equal((await send({type:"signal", action:"upload"})).result.error, "format");
    assert.equal((await send({type:"visual", action:"cancel", operation:"one"})).result.ok, true);
    assert.deepEqual(calls, []);
});

test("one create, attach and stop use the exact allocated ID", async () => {
    const body = "v=0\r\nm=audio 9\r\n";
    const {send, calls} = fakePage({respond: (path, options) => {
        if (path.endsWith("/calls")) {
            assert.equal(JSON.parse(options.body).sdp, body);
            return new Response(body, {headers: {Location: "/calls/rtc_local"}});
        }
        return new Response("");
    }});
    assert.deepEqual((await send({type:"signal", action:"create", offer:body})).result,
        {id:"rtc_local", answer:body});
    for (const action of ["attach", "stop"])
        assert.equal((await send({type:"signal", action, callID:"rtc_local"})).result.ok, true);
    assert.deepEqual(calls.filter(x => !x.path.includes("auth")).map(x => x.path), [
        "/backend-api/tbo/local-dot/voice/calls",
        "/backend-api/tbo/local-dot/voice/calls/rtc_local/attach",
        "/backend-api/tbo/local-dot/voice/calls/rtc_local/stop"
    ]);
});

test("Android photo request is a single JPEG and question, followed by a correlated reply", async () => {
    let uploads = 0, posts = 0;
    const {send, messages} = fakePage({respond: (path, options) => {
        if (path === "/backend-api/tbo/local-dot") return Response.json(sample);
        if (path.endsWith("/files")) {
            uploads++;
            assert.equal(options.body.get("file").type, "image/jpeg");
            return Response.json({id:"file", room_id:"room"});
        }
        if (path.endsWith("/messages")) {
            posts++;
            const contents = JSON.parse(options.body).content;
            assert.equal(contents.text,"What colour?");
            assert.equal(contents.attachments[0].file_id, "file");
            return Response.json({id:"msg",room_id:"room",content:contents});
        }
        if (path.includes("/messages?")) return Response.json({ items: [
            {id:"reply",reply_to_message_id:"msg",role:"assistant",content:{text:"Purple."}}
        ]});
        throw new Error("unexpected path");
    }});
    const photo = (action, payload) => send({type:"visual", action, operation:"op1", payload}).then(x=>x.result);
    const upload = await photo("upload", {image:"/9j/AA==", measure:"1"});
    assert.equal(upload.room, "room");
    assert.equal(upload.file, "file");
    const message = await photo("post", {room:upload.room, file:upload.file, question:"What colour?", measure:"1"});
    assert.equal(message.confirmed, true);
    assert.deepEqual(await photo("reply", {room:"room", message:"msg"}), {text:"Purple.", linked:true});
    assert.equal(uploads,1);
    assert.equal(posts,1);
    assert.doesNotMatch(JSON.stringify(messages), /NEVER_RETURN|Authorization|accessToken/);
});
