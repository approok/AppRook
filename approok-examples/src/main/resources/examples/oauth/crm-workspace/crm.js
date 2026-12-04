"use strict";

const element = (id) => document.getElementById(id);
const connection = "oauth/connections/google-calendar";
const signIn = element("sign-in");
const connect = element("connect");
const disconnect = element("disconnect");
const refresh = element("refresh");
const fields = element("meeting-fields");
const form = element("meeting-form");
const details = element("connection-detail");
const notice = element("notice");
const meetingLink = element("meeting-link");
const start = element("meeting-start");
const end = element("meeting-end");
let user = null;
let state = "loading";
let busy = false;

const messages = {
  identity_not_linked: "Bu Google hesabı bir CRM kullanıcısıyla eşleştirilmemiş.",
  invalid_identity: "Google kimliği doğrulanamadı. Yeniden giriş yap.",
  calendar_account_mismatch: "Takvim iznini, CRM’e giriş yaptığın Google hesabıyla ver.",
  invalid_calendar_identity: "Takvim hesabı doğrulanamadı. Bağlantıyı yeniden dene.",
  invalid_authorization_state: "Takvim bağlantı isteği sona erdi. Bu oturumdan yeniden başlat.",
  authorization_not_granted: "Google Takvim izni verilmedi.",
  revocation_pending: "Önce önceki bağlantının iptalini tamamla.",
  disconnected_local_revocation_failed: "CRM erişimi kapandı. Google iptalini yeniden deneyebilirsin.",
  reconnect_required: "Google erişimi sona erdi. Takvimini yeniden bağla.",
  session_required: "CRM oturumu sona erdi. Google ile yeniden giriş yap.",
  invalid_event: "Geçerli bir toplantı adı, başlangıç ve bitiş saati gir."
};

function announce(message, error = false) {
  notice.textContent = message;
  notice.hidden = !message;
  notice.classList.toggle("error", error);
}

function errorMessage(code, fallback) {
  return Object.hasOwn(messages, code) ? messages[code] : fallback;
}

function render() {
  const signedIn = user !== null;
  const linked = state === "connected";
  const pending = state === "revocation_pending";
  element("account").classList.toggle("signed-in", signedIn);
  element("session-label").textContent = user ?? (state === "loading" ? "Oturum kontrol ediliyor" : "Oturum açılmadı");
  signIn.hidden = signedIn || state !== "signed_out";
  connect.hidden = !signedIn || state !== "disconnected";
  disconnect.hidden = !signedIn || !(linked || pending);
  disconnect.textContent = pending ? "İptali yeniden dene" : "Bağlantıyı kaldır";
  refresh.hidden = state !== "unavailable" && state !== "disconnecting";
  connect.disabled = busy;
  disconnect.disabled = busy;
  refresh.disabled = busy;
  fields.disabled = busy || !signedIn || !linked;
  element("form-hint").textContent = linked ? "Toplantı Google hesabının birincil takvimine eklenir."
    : "Toplantı planlamak için Google Takvim’ini bağla.";

  const labels = {
    loading: ["Kontrol ediliyor", "CRM oturumu ve takvim bağlantısı yükleniyor."],
    signed_out: ["Google ile giriş gerekiyor", "Takvimini bağlamak için CRM oturumu aç."],
    disconnected: ["Bağlı değil", "Giriş yaptığın Google hesabının takvimine izin ver."],
    connected: ["Bağlı", "Google Takvim bağlantısı bu CRM kullanıcısına ait."],
    disconnecting: ["İptal ediliyor", "Google bağlantısının iptali sürüyor."],
    revocation_pending: ["İptal bekliyor", "Takvim erişimi kapalı. Google iptali yeniden denenebilir."],
    unavailable: ["Durum yüklenemedi", "Bağlantı durumunu yeniden kontrol et."]
  };
  const [label, detail] = labels[state];
  element("connection-status").textContent = label;
  details.textContent = detail;
}

async function call(url, options) {
  const response = await fetch(url, { cache: "no-store", ...options });
  const type = response.headers.get("Content-Type") ?? "";
  const data = type.includes("application/json") ? await response.json() : {};
  return { response, data };
}

async function sync() {
  try {
    const { response, data } = await call("oidc/session");
    if (response.status === 401) {
      user = null;
      state = "signed_out";
      meetingLink.hidden = true;
      return;
    }
    if (!response.ok || typeof data.userId !== "string") throw new Error("session_unavailable");
    user = data.userId;
    const calendar = await call(`${connection}/status`);
    if (calendar.response.status === 401) {
      user = null;
      state = "signed_out";
      meetingLink.hidden = true;
      return;
    }
    if (!calendar.response.ok || !["connected", "disconnected", "disconnecting", "revocation_pending"].includes(calendar.data.status)) {
      throw new Error("status_unavailable");
    }
    state = calendar.data.status;
  } catch {
    state = "unavailable";
  } finally {
    render();
  }
}

function routeNotice() {
  const url = new URL(window.location.href);
  const login = url.searchParams.get("login");
  const calendar = url.searchParams.get("calendar");
  if (login === null && calendar === null) return;
  if (calendar === "connected" && state === "connected") announce("Google Takvim bağlandı.");
  else if (calendar !== null && calendar !== "connected") announce(errorMessage(calendar, "Google Takvim bağlanamadı. Yeniden dene."), true);
  else if (login !== null && login !== "connected") announce(errorMessage(login, "Google ile giriş tamamlanamadı. Yeniden dene."), true);
  url.searchParams.delete("login");
  url.searchParams.delete("calendar");
  history.replaceState(null, "", url);
}

async function action(operation) {
  if (busy) return;
  busy = true;
  announce("");
  render();
  try {
    await operation();
  } catch {
    announce("CRM’e ulaşılamadı. Biraz sonra yeniden dene.", true);
    await sync();
  } finally {
    busy = false;
    render();
  }
}

connect.addEventListener("click", () => action(async () => {
  const { response, data } = await call(`${connection}/authorize`, { method: "POST" });
  if (response.ok && typeof data.authorizationUrl === "string") {
    window.location.assign(data.authorizationUrl);
    return;
  }
  announce(errorMessage(data.error, "Takvim bağlantısı başlatılamadı."), true);
  await sync();
}));

disconnect.addEventListener("click", () => action(async () => {
  const { response, data } = await call(connection, { method: "DELETE" });
  if (response.status === 204) {
    meetingLink.hidden = true;
    announce("Google Takvim bağlantısı kaldırıldı.");
  } else {
    announce(errorMessage(data.error, "Takvim bağlantısı kaldırılamadı."), true);
  }
  await sync();
}));

refresh.addEventListener("click", () => action(sync));

form.addEventListener("submit", (event) => {
  event.preventDefault();
  if (busy || state !== "connected") return;
  const summary = element("summary").value.trim();
  const startDate = new Date(start.value);
  const endDate = new Date(end.value);
  if (!summary || !(endDate > startDate)) {
    announce("Toplantı adı zorunlu. Bitiş saati başlangıçtan sonra olmalı.", true);
    return;
  }
  action(async () => {
    meetingLink.hidden = true;
    const { response, data } = await call(`${connection}/events`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ summary, start: startDate.toISOString(), end: endDate.toISOString() })
    });
    if (response.status === 201) {
      element("summary").value = "";
      announce(`“${summary}” toplantısı Google Takvim’e eklendi.`);
      displayMeetingLink(data.htmlLink);
    } else {
      announce(errorMessage(data.error, "Toplantı oluşturulamadı."), true);
      await sync();
    }
  });
});

function displayMeetingLink(value) {
  if (typeof value !== "string") return;
  try {
    const url = new URL(value);
    const calendarPage = url.hostname === "calendar.google.com"
      || (url.hostname === "www.google.com" && url.pathname.startsWith("/calendar/"));
    if (url.protocol !== "https:" || url.username || url.password || url.port || !calendarPage) return;
    meetingLink.href = url.href;
    meetingLink.hidden = false;
  } catch {
    meetingLink.hidden = true;
  }
}

function localValue(date) {
  const pad = (value) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

const nextHalfHour = (Math.floor(Date.now() / 1800000) + 1) * 1800000;
start.value = localValue(new Date(nextHalfHour));
end.value = localValue(new Date(nextHalfHour + 1800000));
element("time-zone").textContent = `Saat dilimi ${Intl.DateTimeFormat().resolvedOptions().timeZone}`;
sync().then(routeNotice);
