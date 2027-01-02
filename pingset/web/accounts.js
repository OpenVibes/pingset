// Signing in, single sign-on and the People page. Accounts kit 1: the same file in every app, don't change it here.
//
//   const acc = accounts({ app: "Hourloft", header: "X-Hourloft", removes: "its calendars and its agents' keys" });
//   await acc.signIn(box, { done })                  the form: the single sign-on button, Sign in, Create account
//   acc.noAccess(box, me, signOut)                   signed in, but nothing is switched on yet
//   await acc.people(box, me)                        for admins: who is here and what each of them may use
//   await acc.signOn(box, me, { back, changed })     in a person's own settings: connect or disconnect single sign-on
//
// Each fills the element it is given; headings and the scene around it belong to the app. Colours come from accounts.css.
// `call(method, path, body)` may be the app's own request function; it must throw an Error whose message a person can read.

const SVG = "http://www.w3.org/2000/svg";

function h(tag, ...kids) {
  const [name, ...classes] = tag.split("."), el = document.createElement(name);
  if (classes.length) el.className = classes.join(" ");
  const props = kids[0] && typeof kids[0] === "object" && !Array.isArray(kids[0]) && !(kids[0] instanceof Node) ? kids.shift() : {};
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith("on")) el.addEventListener(k.slice(2), v);
    else if (k === "checked" || k === "value" || k === "disabled") el[k] = v;
    else el.setAttribute(k, v === true ? "" : v);
  }
  el.append(...kids.flat(Infinity).filter((x) => x !== null && x !== undefined && x !== false));
  return el;
}

function key() {
  const s = document.createElementNS(SVG, "svg"), p = document.createElementNS(SVG, "path");
  for (const [k, v] of Object.entries({ viewBox: "0 0 24 24", width: 18, height: 18, fill: "none", stroke: "currentColor", "stroke-width": 1.8, "stroke-linecap": "round", "stroke-linejoin": "round", "aria-hidden": "true" })) s.setAttribute(k, v);
  p.setAttribute("d", "M14.5 9.5a5 5 0 1 0-4 4.9l1.5 1.6h2v2h2v2h4v-3.5l-5.8-5.8c.2-.4.3-.8.3-1.2ZM8 9.5h.01");
  s.append(p);
  return s;
}

function ago(iso) {
  const s = (Date.now() - new Date(iso)) / 1000;
  if (!(s >= 0)) return "just now";
  for (const [n, one] of [[86400, "day"], [3600, "hour"], [60, "minute"]]) if (s >= n) { const c = Math.floor(s / n); return `${c} ${one}${c > 1 ? "s" : ""} ago`; }
  return "just now";
}

// "Mozilla/5.0 (X11; Linux …) Chrome/…" means nothing to most people.
function device(name) {
  if (!/^Mozilla\//.test(name)) return name;
  const find = (list) => list.find(([, sign]) => sign.test(name))?.[0];
  const what = find([["Edge", /Edg/], ["Opera", /OPR\//], ["Firefox", /Firefox|FxiOS/], ["Chrome", /Chrome|CriOS/], ["Safari", /Safari/]]) || "Browser";
  const where = find([["Android", /Android/], ["iPhone", /iPhone/], ["iPad", /iPad/], ["Mac", /Mac OS X/], ["Windows", /Windows/], ["Linux", /Linux|X11/]]);
  return where ? `${what} on ${where}` : what;
}

const button = (label, run, cls = "") => h("button.acc-btn" + cls, { type: "button", onclick: run }, label);

/** A small dialog. Resolves with the value of the button that closed it, or null. */
function ask(title, body, actions) {
  return new Promise((done) => {
    const box = h("dialog.acc.acc-dialog", { "aria-label": title }, h("h3", title), body,
      h("div.acc-row.acc-end", actions.map(([label, value, cls]) => button(label, () => { box.returnValue = value; box.close(value); }, cls))));
    box.addEventListener("close", () => { box.remove(); done(box.returnValue || null); });
    box.addEventListener("click", (e) => { if (e.target === box) box.close(""); });
    document.body.append(box);
    box.showModal();
  });
}
const sure = (title, text, label) => ask(title, h("p", text), [["Cancel", ""], [label, "yes", ".acc-main"]]);

export function accounts({ app, header = "X-App", base = "/api/v1", removes = "everything that belongs to it", call } = {}) {
  const REMEMBER = `${app}-email`.toLowerCase().replace(/\s+/g, "-");       // only the address, so coming back is one field
  const recall = () => { try { return localStorage.getItem(REMEMBER) || ""; } catch { return ""; } };
  const remember = (v) => { try { localStorage.setItem(REMEMBER, v); } catch { /* private window */ } };

  const ask_server = call || (async (method, path, body) => {
    const r = await fetch(base + path, { method, credentials: "same-origin", headers: { [header]: "1", ...(body ? { "Content-Type": "application/json" } : {}) }, body: body && JSON.stringify(body) });
    const got = await r.json().catch(() => null);
    if (!r.ok) throw new Error(typeof got?.detail === "string" ? got.detail : got?.detail?.[0]?.msg || "That didn't work. Try again.");
    return got;
  });

  // ------------------------------------------------------------------ the door

  /** done(answer, made): the server's answer, and whether the account is new. `more(making)`: the app's own extra fields,
   *  {nodes, values()}; `wanted`: "new" opens Create account. Returns {first}: nobody has an account here yet. */
  async function signIn(box, { done, more = () => null, wanted = "", email: known = "" }) {
    const st = await ask_server("GET", "/auth/state").catch(() => ({})), first = !!st.needs_owner, open = first || st.registration_open !== false;
    let making = open && (first || wanted === "new");
    const form = h("div"), tabs = h("div.acc-doors", { role: "tablist", "aria-label": "Sign in or create an account" });
    const email = h("input", { type: "email", name: "email", autocomplete: "username", required: true, value: known || (first ? "" : recall()) });

    function draw() {
      const name = h("input", { name: "name", autocomplete: "name", maxlength: 80 });
      const pass = h("input", { type: "password", name: "password", autocomplete: making ? "new-password" : "current-password", required: true, minlength: making ? 10 : undefined });
      const eye = h("button.acc-eye", { type: "button", "aria-pressed": "false", onclick: () => {
        const show = pass.type === "password";
        pass.type = show ? "text" : "password"; eye.textContent = show ? "Hide" : "Show"; eye.setAttribute("aria-pressed", String(show)); pass.focus();
      } }, "Show");
      const wrong = h("p.acc-wrong", { role: "alert" }), go = h("button.acc-btn.acc-main.acc-wide", { type: "submit" }, making ? "Create account" : "Sign in"), extra = more(making);
      tabs.replaceChildren(...(first || !open ? [] : [[false, "Sign in"], [true, "Create account"]].map(([v, label]) =>
        h("button", { type: "button", role: "tab", "aria-selected": String(v === making), onclick: () => { making = v; draw(); } }, label))));
      form.replaceChildren(h("form", { onsubmit: async (e) => {
        e.preventDefault(); wrong.textContent = ""; go.disabled = true;
        try {
          const mail = email.value.trim();
          const got = await ask_server("POST", making ? "/auth/register" : "/auth/login", { email: mail, password: pass.value, device: device(navigator.userAgent), ...(making ? { name: name.value.trim() } : {}), ...(extra?.values?.() || {}) });
          remember(mail);
          await done(got, making);
        } catch (x) { wrong.textContent = x.message; } finally { go.disabled = false; }
      } }, making ? h("label", "Your name", name) : null, h("label", "Email", email), h("label", "Password", h("span.acc-pass", pass, eye)),
        making ? h("p.acc-hint", "At least 10 characters." + (first ? " The first account owns this server and may do everything." : st.approval ? " An admin of this server lets you in." : "")) : null,
        extra?.nodes || null, wrong, go,
        making ? null : h("p.acc-hint", "Forgot your password? An admin of this server can set a new one under Settings, People.")));
      setTimeout(() => { if (!form.contains(document.activeElement)) (making ? name : email.value ? pass : email).focus({ preventScroll: true }); }, 30);     // never away from a field somebody is already in
    }
    draw();
    box.replaceChildren(h("div.acc.acc-door", st.sso ? [h("a.acc-btn.acc-wide.acc-sso", { href: st.sso.start }, key(), "Continue with " + st.sso.name), h("div.acc-or", first ? "or make an account here" : "or with your email")] : null, tabs, form));
    return { first };
  }

  function noAccess(box, me, signOut) {
    const waits = me.status === "waiting";
    box.replaceChildren(h("div.acc.acc-door", h("h2", waits ? "Almost there" : "Nothing is switched on yet"),
      h("p", waits ? "An admin of this server has to let you in." : "Your account is ready. Ask an admin of this server to switch on what you need, under Settings, People."),
      h("p.acc-hint", "Signed in as " + me.email), h("div.acc-row", button("Look again", () => location.reload(), ".acc-main"), button("Sign out", signOut))));
  }

  // ------------------------------------------------------------------ a person's own settings

  async function signOn(box, me, { back = location.pathname + location.hash, changed = () => location.reload() } = {}) {
    const sso = (await ask_server("GET", "/auth/state")).sso;
    if (!sso && !me.sso) return box.replaceChildren();
    const wrong = h("p.acc-wrong", { role: "alert" });
    box.replaceChildren(h("div.acc", h("p.acc-hint", me.sso ? `On: one click opens ${app} when you are signed in there.` : `Connect it once, then one click opens ${app}.`),
      me.sso ? button("Disconnect", () => ask_server("DELETE", "/auth/sso").then(changed, (x) => { wrong.textContent = x.message; }))
        : h("a.acc-btn", { href: `${sso.start}?connect=1&next=${encodeURIComponent(back)}` }, key(), "Connect " + sso.name), wrong));
  }

  // ------------------------------------------------------------------ people, for admins

  async function people(box, me) {
    const open = new Set(), wrong = h("p.acc-wrong", { role: "alert" }), list = h("div");       // open: whose access is unfolded
    let all = await ask_server("GET", "/users");
    const set = (r) => { all = r; draw(); }, run = (job) => { wrong.textContent = ""; return job.then(set).catch((x) => { wrong.textContent = x.message; draw(); wrong.scrollIntoView({ block: "nearest" }); }); };
    const change = (u, body) => run(ask_server("PATCH", "/users/" + u.id, body));
    const sw = (on, label, flip) => h("input", { type: "checkbox", role: "switch", checked: on, "aria-label": label, onchange: (e) => flip(e.target.checked) });

    // What a feature needs is switched on with it, and off with it.
    function switches(have, save) {
      const feature = (id) => all.features.find((x) => x.id === id);
      const flip = (f, on) => {
        const next = new Set(have);
        if (on) for (let x = f; x; x = feature(x.needs)) next.add(x.id);
        else { next.delete(f.id); for (let again = true; again;) { again = false; for (const x of all.features) if (next.has(x.id) && x.needs && !next.has(x.needs)) { next.delete(x.id); again = true; } } }
        return save([...next]);
      };
      return h("div", all.features.map((f) => h("label.acc-switch", h("span", h("b", f.name), h("small", f.about)), sw(have.includes(f.id), f.name, (on) => flip(f, on)))));
    }

    function newcomers() {
      const names = all.features.filter((f) => all.signup.features.includes(f.id)).map((f) => f.name);
      return h("div.acc-line", h("div.acc-grow", h("b", "New people"), h("small", "Anybody who reaches this page can create an account. " + (all.features.length ? "It starts with: " + (names.join(", ") || "nothing") + "." : "") + (all.signup.approve ? " An admin lets them in first." : ""))),
        button("Change", () => {
          const body = h("div"), save = (b) => run(ask_server("PUT", "/signup", b)).then(fill);
          const fill = () => body.replaceChildren(h("p.acc-hint", "For accounts made from now on. Nobody gets admin rights by signing up."), switches(all.signup.features, (features) => save({ features })),
            h("label.acc-switch.acc-last", h("span", h("b", "An admin lets them in first"), h("small", "Until then they see nothing")), sw(all.signup.approve, "An admin lets them in first", (approve) => save({ approve }))));
          fill(); ask("What new people get", body, [["Done", "", ".acc-main"]]);
        }));
    }

    async function password(u) {
      if (!await sure(`Set a new password for ${u.name}?`, "Their other devices are signed out. You get the new password to hand over; they can change it in their settings.", "Set a new password")) return;
      try {
        const r = await ask_server("POST", `/users/${u.id}/password`, {});
        await ask("New password", h("div", h("p", `For ${u.email}. It isn't shown again.`), h("code.acc-code", r.password)), [["Done", "", ".acc-main"]]);
      } catch (x) { wrong.textContent = x.message; }
    }
    const remove = async (u) => { if (await sure(`Remove ${u.name}?`, `The account and ${removes} are deleted for good.`, "Remove")) await run(ask_server("DELETE", "/users/" + u.id)); };

    function person(u) {
      const mine = u.id === me.id, fixed = mine || u.role === "owner" || (u.role === "admin" && me.role !== "owner"), waits = u.status === "waiting", off = u.status === "blocked", on = open.has(u.id);
      const tags = [mine && "You", { owner: "Owner", admin: "Admin" }[u.role], waits && "Waits", off && "Switched off", u.sso && "Single sign-on"].filter(Boolean);
      const head = h("div.acc-line", h("div.acc-grow", h("b", u.name), tags.map((t) => h("span.acc-tag", t)), h("small", u.email + (waits ? ` · signed up ${ago(u.created_at)}` : u.last_seen_at ? ` · here ${ago(u.last_seen_at)}` : ""))),
        waits ? [button("Turn away", () => remove(u)), button("Let in", () => { open.add(u.id); change(u, { status: "active" }); }, ".acc-main")]
          : h("button.acc-btn", { type: "button", "aria-expanded": String(on), onclick: () => { on ? open.delete(u.id) : open.add(u.id); draw(); } }, on ? "Close" : "Open"));
      if (waits || !on) return h("article" + (off ? ".acc-off" : ""), head);
      return h("article" + (off ? ".acc-off" : ""), head, h("div.acc-more",
        u.role !== "member" ? h("p.acc-hint", u.role === "owner" ? "Owns this server and may do everything." : "May do everything, and looks after people like the owner does.") : switches(u.features, (features) => change(u, { features })),
        u.devices.length ? h("h4", "Signed in on") : null,
        u.devices.map((d) => h("div.acc-line.acc-slim", h("div.acc-grow", device(d.name), h("small", "used " + ago(d.last_used_at))), fixed && !mine ? null : button("Sign out", () => run(ask_server("POST", `/users/${u.id}/sign-out`, { device: d.id }))))),
        fixed ? null : h("div.acc-row", me.role === "owner" ? button(u.role === "admin" ? "No longer an admin" : "Make an admin", async () => {
          if (u.role === "admin" || await sure(`Make ${u.name} an admin?`, "Admins see everybody here and decide what they may use.", "Make an admin")) change(u, { role: u.role === "admin" ? "member" : "admin" });
        }) : null, button("New password", () => password(u)), button(off ? "Switch on again" : "Switch off", () => change(u, { status: off ? "active" : "blocked" })), button("Remove", () => remove(u)))));
    }

    const draw = () => list.replaceChildren(newcomers(), ...all.users.map(person));
    draw();
    box.replaceChildren(h("div.acc.acc-people", wrong, list));
  }

  return { signIn, noAccess, signOn, people };
}
