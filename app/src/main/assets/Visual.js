// Runs only in DotBrowser's isolated WKContentWorld. No URL supplied by a message or file is followed.
if (location.origin !== "https://chatgpt.com" || window !== window.top) return { error: "login" };
const valid = x => typeof x === "string" && /^[A-Za-z0-9_~-][A-Za-z0-9_~.-]{0,199}$/.test(x);
if (!valid(operation)) return { error: "format" };
const outstanding = globalThis.dotVisualRequests ??= new Map();
const prepared = globalThis.dotVisualRooms ??= new Map();
const forget = () => {
    const entry = prepared.get(operation);
    if (entry) clearTimeout(entry.timer);
    prepared.delete(operation);
};
if (action === "cancel") {
    forget();
    outstanding.get(operation)?.abort();
    return { ok: true };
}
if (!["upload", "post", "reply"].includes(action) || outstanding.has(operation)
    || !valid(target.id) || !valid(target.thread) || !valid(target.workspace)) return { error: "format" };

const prior = prepared.get(operation);
forget();
if (prior && (prior.workspace !== target.workspace || prior.dot !== target.id || prior.thread !== target.thread))
    return { error: "changed" };
const call = payload.expires !== undefined && globalThis.dotPhotoCall?.matches(target)
    ? globalThis.dotPhotoCall : undefined;
if (prior?.call && prior.call !== call) return {error:"changed"};
const controller = new AbortController();
outstanding.set(operation, controller);
let submitted = false;
const expired = () => payload.expires !== undefined &&
    (!Number.isFinite(Number(payload.expires)) || Date.now() >= Number(payload.expires));
try {
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(action === "upload" ? 45000 : 15000)]);
    const request = (path, headers = {}, body) => {
        signal.throwIfAborted();
        // WebKit may have been suspended between authentication, upload and message submission.
        if (expired()) throw new Error("expired");
        if (call && call !== globalThis.dotPhotoCall) throw new Error("ended");
        if (action === "post" && body) submitted = true;
        return fetch(path, { method: body ? "POST" : "GET", body, headers, signal,
            cache: "no-store", mode: "same-origin", credentials: "same-origin", redirect: "error" });
    };
    const rejected = res => ({ error: "http", status: res.status });
    // A capability for a single GET of this profile in the isolated web world. An old
    // room is never reused. Every write requires a fresh session AND fresh profile.
    const profilePath = "/backend-api/tbo/" + target.id;
    const schedulePostRead = (headers, room, file) => {
        signal.throwIfAborted();
        if (expired()) throw new Error("expired");
        const lifetime = 3000;
        const entry = {workspace: target.workspace, dot: target.id, thread: target.thread, room, file, call,
            until: Math.min(Date.now() + lifetime, Number(payload.expires) || Infinity),
            deadline: performance.now() + lifetime,
            read: nextSignal => fetch(profilePath, {method:"GET", headers, signal:nextSignal,
                cache:"no-store", mode:"same-origin", credentials:"same-origin", redirect:"error"})};
        entry.timer = setTimeout(() => { if (prepared.get(operation) === entry) forget(); }, lifetime);
        prepared.set(operation, entry);
    };
    const start = performance.now();
    if (expired()) return {error:"expired"};
    if (prior && (action !== "post" || payload.file !== prior.file || payload.room !== prior.room))
        return {error:"changed"};
    const lookupOnce = action === "upload" ? call?.take()
        : prior && start < prior.deadline && Date.now() < prior.until ? prior.read : undefined;
    const read = lookupOnce ? lookupOnce(signal).then(response => ({response, end: performance.now()}))
        .catch(() => null) : null;
    const auth = await request("/api/auth/session");
    if (!auth.ok) return rejected(auth);
    const session = await auth.json();
    if (!session.accessToken || !session.account?.id) return { error: "login" };
    if (session.account.id !== target.workspace) return { error: "changed" };
    const headers = { Authorization: "Bearer " + session.accessToken, "ChatGPT-Account-Id": target.workspace };
    const authorized = performance.now();
    const early = await read;
    // At most one fallback GET with fresh authorization. Never retry an upload or message.
    const reusedRead = early && ![401,403].includes(early.response.status);
    const profile = reusedRead ? early.response : await request(profilePath, headers);
    if (!profile.ok) return rejected(profile);
    const dot = await profile.json();
    if (dot.id !== target.id || !valid(dot.messaging_room_id)) return { error: "changed" };
    let lookup = reusedRead ? early.end - start : performance.now() - authorized;
    if (!dot.active_root_thread_id) {
        const before = performance.now();
        const index = await request("/backend-api/tbo?limit=25&include_room_preview=false", headers);
        if (!index.ok) return rejected(index);
        const item = (await index.json()).items?.find(entry => entry.id === target.id);
        if (item?.active_root_thread_id !== target.thread ||
            (item.messaging_room_id && item.messaging_room_id !== dot.messaging_room_id)) return { error: "changed" };
        lookup += performance.now() - before;
    } else if (dot.active_root_thread_id !== target.thread) return { error: "changed" };
    const room = dot.messaging_room_id;
    const checked = performance.now();
    const timing = () => payload.measure === "1" ? { timing: {
        auth: (authorized - start) / 1000, profile: lookup / 1000,
        transfer: (performance.now() - checked) / 1000, parallel: !!reusedRead
    }} : {};
    const root = "/backend-api/messaging/rooms/" + room;
    if (action === "upload") {
        if (typeof payload.image !== "string" || payload.image.length > 6000000) return { error: "format" };
        const bytes = Uint8Array.fromBase64 ? Uint8Array.fromBase64(payload.image)
            : Uint8Array.from(atob(payload.image), ch => ch.charCodeAt(0));
        if (bytes[0] !== 255 || bytes[1] !== 216 || bytes[2] !== 255) return { error: "format" };
        const form = new FormData();
        form.append("file", new Blob([bytes], { type: "image/jpeg" }), "glasses.jpg");
        const uploaded = await request(root + "/files", headers, form);
        if (!uploaded.ok) return rejected(uploaded);
        const info = await uploaded.json();
        if (!valid(info.id) || (info.room_id && info.room_id !== room)) return { error: "format" };
        if (payload.measure === "1") schedulePostRead(headers, room, info.id);
        return { room, file: info.id, ...timing() };
    }
    if (room !== payload.room) return { error: "changed" };
    if (action === "post") {
        if (!valid(payload.file) || typeof payload.question !== "string" ||
            !payload.question.trim() || payload.question.length > 2000) return { error: "format" };
        const data = { content: { text: payload.question, attachments: [{ type: "file", file_id: payload.file }] },
                       request_id: operation, idempotency_token: operation };
        const post = await request(root + "/messages", { ...headers, "Content-Type": "application/json" }, JSON.stringify(data));
        if (!post.ok) return post.status >= 500 || post.status === 408 ? { error: "uncertain" } : rejected(post);
        const receipt = await post.json();
        const id = receipt.id ?? receipt.message_id;
        if (!valid(id) || (receipt.room_id && receipt.room_id !== room)) return { error: "uncertain" };
        const files = receipt.content?.attachments;
        const confirmed = Array.isArray(files) && files.some(f => f.file_id === payload.file || f.file?.id === payload.file);
        if (call && call === globalThis.dotPhotoCall && !signal.aborted && !expired())
            call.arm(headers.Authorization);
        return { room, id, confirmed, ...timing() };
    }
    if (!valid(payload.message)) return { error: "format" };
    const latest = await request(root + "/messages?limit=32&after=" + encodeURIComponent(payload.message), headers);
    if (!latest.ok) return rejected(latest);
    const history = await latest.json();
    const messages = history.items ?? history.data;
    if (!Array.isArray(messages)) return { error: "format" };
    for (const row of messages) {
        if ((row.room_id && row.room_id !== room) || (row.id ?? row.message_id) === payload.message) continue;
        if (row.role !== "assistant" && !row.account_user_id?.startsWith("calpico-member-")) continue;
        const parent = row.reply_to_message_id ?? row.message_metadata?.reply_to_message_id;
        if (parent && parent !== payload.message) continue;
        const text = row.content?.text ?? row.text;
        if (typeof text === "string" && text.trim()) return { text: text.trim().slice(0, 3000), linked: parent === payload.message };
    }
    return {};
} catch {
    return { error: submitted ? "uncertain" : expired() ? "expired" : "network" };
} finally {
    controller.abort();
    if (outstanding.get(operation) === controller) outstanding.delete(operation);
}
