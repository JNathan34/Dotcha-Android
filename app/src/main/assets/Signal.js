// Same-origin signaling adapted from Dot Watch (see DotWatch-LICENSE.txt).
// Executed in the Android WebView's isolated content world.
// Credentials are used only by this web origin. Never return HTTP bodies on error.
if (location.origin !== "https://chatgpt.com" || window !== window.top)
    return { error: "login" };
if (!["list", "create", "attach", "stop"].includes(action))
    return { error: "format" };

const validID = value => typeof value === "string" &&
    /^[a-zA-Z0-9_~-][a-zA-Z0-9_~.-]{0,199}$/.test(value);
const validCall = value => typeof value === "string" && /^rtc_[a-zA-Z0-9_-]{1,150}$/.test(value);
// Keep both requests for a hangup within the native eight-second check.
// A suspended task that comes back late must not start another stop POST.
const stopUntil = action === "stop" ? Date.now() + 7800 : 0;
const request = (path, options = {}) => {
    const budget = action === "stop" ? Math.min(7800, stopUntil - Date.now())
        : options.method === "POST" ? 60000 : 15000;
    if (budget <= 0) throw new Error("timeout");
    return fetch(path, {
        mode: "same-origin", redirect: "error", credentials: "same-origin", cache: "no-store",
        signal: AbortSignal.timeout(budget),
        ...options
    });
};
const rejected = status => ({ error: "http", status });

// An attached call may supply one read of its own profile, never a write or
// a cached room. No network traffic starts until a hands-free photo is ready.
function photoLookup(workspace, id, thread) {
    let pending, timer;
    function clear() {
        clearTimeout(timer);
        pending = undefined;
    }
    return {
        clear,
        matches: t => t.workspace === workspace && t.id === id && t.thread === thread,
        arm(authorization) {
            clear();
            const lifetime = 60000;
            pending = {
                until: Date.now() + lifetime, deadline: performance.now() + lifetime,
                read: signal => fetch("/backend-api/tbo/" + id, {method:"GET", signal,
                    headers:{Authorization:authorization, "ChatGPT-Account-Id":workspace},
                    cache:"no-store", mode:"same-origin", credentials:"same-origin", redirect:"error"})
            };
            timer = setTimeout(clear, lifetime);
        },
        take() {
            const entry = pending;
            clear();
            if (entry && Date.now() < entry.until && performance.now() < entry.deadline) return entry.read;
        }
    };
}

// Invalidate even if stopping the call fails or an earlier attach completes late.
globalThis.dotPhotoCall?.clear();
globalThis.dotPhotoCall = undefined;
const generation = globalThis.dotPhotoGeneration = {};

try {
    const auth = await request("/api/auth/session");
    if (!auth.ok) return rejected(auth.status);
    const session = await auth.json();
    const workspace = session.account?.id;
    if (!session.accessToken || !validID(workspace)) return { error: "login" };
    const headers = {
        Authorization: "Bearer " + session.accessToken,
        "ChatGPT-Account-Id": workspace,
        "Content-Type": "application/json"
    };
    if (action === "list") {
        const result = await request("/backend-api/tbo?limit=25&include_room_preview=false", { headers });
        if (!result.ok) return rejected(result.status);
        const list = await result.json();
        if (!Array.isArray(list.items)) return { error: "format" };
        const dots = list.items.filter(item => validID(item?.id) && validID(item.active_root_thread_id))
            .map(item => ({
                workspace, id: item.id, thread: item.active_root_thread_id,
                name: (typeof item.display_name === "string" && item.display_name.trim().slice(0, 80)) || "Dot"
            }));
        return { dots };
    }
    if (workspace !== target.workspace) return { error: "changed" };
    if (!validID(target.id)) return { error: "format" };
    let path = "/backend-api/tbo/" + target.id + "/voice/calls";
    const options = { method: "POST", headers };
    if (action === "create") {
        options.body = JSON.stringify({ sdp: offer });
    } else {
        if (!validCall(callID)) return { error: "format" };
        path += "/" + callID + "/" + action;
    }
    const result = await request(path, options);
    // A conflict on an old call's stop is not a rejection of a new call.
    // Do not infer successful termination or forward the response body.
    if (action === "stop" && result.status === 409) return { error: "stopConflict", status: 409 };
    if (!result.ok && !(action === "stop" && [404, 410].includes(result.status)))
        return rejected(result.status);
    if (action === "attach" && validID(target.thread) && globalThis.dotPhotoGeneration === generation) {
        const lookup = photoLookup(workspace, target.id, target.thread);
        lookup.arm(headers.Authorization);
        globalThis.dotPhotoCall = lookup;
    }
    if (action !== "create") return { ok: true };
    const id = result.headers.get("Location")?.split(/[?#]/)[0].split("/").filter(Boolean).pop();
    if (!validCall(id)) return { error: "unknownCall" };
    // Preserve the ID for cleanup even if reading the answer fails.
    const answer = await result.text().catch(() => "");
    return { id, answer: answer.length <= 131072 && answer.startsWith("v=0") ? answer : "" };
} catch {
    return { error: action === "create" ? "unknownCall" : "network" };
}
