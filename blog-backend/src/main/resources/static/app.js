const API = "/api/articles";
const state = { page: 0, size: 6, total: 0, article: null, editing: false, route: "articles", user: null, authMode: "login" };

const $ = (selector) => document.querySelector(selector);
const els = {
  grid: $("#article-grid"), loading: $("#loading"), empty: $("#empty-state"), pagination: $("#pagination"),
  total: $("#total-count"), pageInfo: $("#page-info"), prev: $("#prev-page"), next: $("#next-page"),
  sectionTitle: $("#section-title"), sectionKicker: $("#section-kicker"), articleDialog: $("#article-dialog"),
  editorDialog: $("#editor-dialog"), editorForm: $("#editor-form"), authDialog: $("#auth-dialog"),
  authForm: $("#auth-form"), toast: $("#toast")
};

function escapeHtml(value = "") {
  const node = document.createElement("div"); node.textContent = value; return node.innerHTML;
}
function date(value) {
  return new Intl.DateTimeFormat("zh-CN", { year: "numeric", month: "short", day: "numeric" }).format(new Date(value));
}
async function request(url, options = {}) {
  const token = localStorage.getItem("blog-token");
  const authorization = token ? { Authorization: `Bearer ${token}` } : {};
  const response = await fetch(url, { headers: { "Content-Type": "application/json", ...authorization, ...options.headers }, ...options });
  const type = response.headers.get("content-type") || "";
  const body = type.includes("json") ? await response.json() : await response.text();
  if (!response.ok) throw new Error(body?.detail || `请求失败（${response.status}）`);
  return { body, response };
}
function toast(message) {
  els.toast.textContent = message; els.toast.classList.add("show");
  clearTimeout(toast.timer); toast.timer = setTimeout(() => els.toast.classList.remove("show"), 2600);
}
function setLoading(value) {
  els.loading.hidden = !value;
  if (value) { els.grid.replaceChildren(); els.empty.hidden = true; els.pagination.hidden = true; }
}
function emptyState(kind = "articles") {
  const hot = kind === "hot";
  const feed = kind === "feed";
  els.empty.innerHTML = `<span aria-hidden="true">✦</span><h3>${hot ? "还没有阅读记录" : feed ? "关注动态还是空的" : "这里还没有文章"}</h3>
    <p>${hot ? "打开几篇文章后，热点排行会出现在这里。" : feed ? "关注作者后，他们发布的文章会按时间出现在这里。" : "从一个问题、一次踩坑，或者今天学到的新知识开始。"}</p>
    ${hot || feed ? "" : '<button class="button button-dark" type="button" data-action="create">写下第一篇</button>'}`;
}
function errorState(message) {
  els.empty.hidden = false;
  els.empty.innerHTML = `<span aria-hidden="true">!</span><h3>暂时无法读取文章</h3><p>${escapeHtml(message)}</p><button class="button button-dark" type="button" data-action="retry">重新加载</button>`;
}
function card(summary, index, score) {
  const article = document.createElement("article");
  article.className = "article-card"; article.tabIndex = 0; article.dataset.id = summary.id;
  const number = String(state.route === "hot" ? index + 1 : state.page * state.size + index + 1).padStart(2, "0");
  article.innerHTML = `<div class="article-number"><span>${state.route === "hot" ? `<b class="rank">${index + 1}</b>` : `NO. ${number}`}</span><span>V${summary.version}</span></div>
    <h3>${escapeHtml(summary.title)}</h3><p>由 ${escapeHtml(summary.author)} 撰写</p>
    ${score == null ? "" : `<span class="hot-score">${Math.round(score)} 次阅读</span>`}
    <footer><span>${date(summary.updatedAt)}</span><span class="arrow" aria-hidden="true">↗</span></footer>`;
  const open = () => openArticle(summary.id);
  article.addEventListener("click", open);
  article.addEventListener("keydown", event => { if (event.key === "Enter" || event.key === " ") { event.preventDefault(); open(); } });
  return article;
}
async function loadArticles() {
  state.route = "articles"; setNav(); setLoading(true);
  emptyState("articles");
  els.sectionKicker.textContent = "LATEST WRITING"; els.sectionTitle.textContent = "最近文章";
  try {
    const { body } = await request(`${API}?page=${state.page}&size=${state.size}`);
    state.total = body.total; els.total.textContent = body.total;
    els.grid.replaceChildren(...body.items.map((item, index) => card(item, index)));
    els.empty.hidden = body.items.length !== 0;
    if (!body.items.length && body.total > 0 && state.page > 0) { state.page--; return loadArticles(); }
    const pages = Math.max(1, Math.ceil(body.total / state.size));
    els.pageInfo.textContent = `${state.page + 1} / ${pages}`;
    els.prev.disabled = state.page === 0; els.next.disabled = state.page + 1 >= pages;
    els.pagination.hidden = body.total <= state.size;
  } catch (error) { errorState(error.message); }
  finally { els.loading.hidden = true; }
}
async function loadHot() {
  state.route = "hot"; setNav(); setLoading(true);
  emptyState("hot");
  els.sectionKicker.textContent = "MOST READ"; els.sectionTitle.textContent = "热门文章";
  try {
    const { body } = await request(`${API}/hot?limit=12`);
    if (!body.available) throw new Error("Redis 暂时不可用，热点榜单稍后恢复");
    els.total.textContent = body.items.length;
    els.grid.replaceChildren(...body.items.map((item, index) => card(item.article, index, item.views)));
    els.empty.hidden = body.items.length !== 0;
  } catch (error) { errorState(error.message); }
  finally { els.loading.hidden = true; }
}
async function loadFeed() {
  state.route = "feed"; setNav(); setLoading(true); emptyState("feed");
  els.sectionKicker.textContent = "FOLLOWING FEED"; els.sectionTitle.textContent = "关注动态";
  els.pagination.hidden = true;
  if (!localStorage.getItem("blog-token")) {
    els.total.textContent = "0"; els.empty.hidden = false; els.loading.hidden = true; openAuth(); return;
  }
  try {
    const { body } = await request("/api/feed?limit=30");
    els.total.textContent = body.items.length;
    els.grid.replaceChildren(...body.items.map((item, index) => card(item, index)));
    els.empty.hidden = body.items.length !== 0;
  } catch (error) {
    if (error.message.includes("401")) openAuth();
    errorState(error.message);
  } finally { els.loading.hidden = true; }
}
function setNav() {
  document.querySelectorAll("[data-nav]").forEach(link => link.classList.toggle("active", link.dataset.nav === state.route));
}
function scrollToContent() {
  document.querySelector(".content-shell").scrollIntoView({ behavior: "smooth", block: "start" });
}
async function openArticle(id) {
  try {
    const { body, response } = await request(`${API}/${id}`);
    state.article = body;
    $("#detail-id").textContent = String(body.id).padStart(3, "0");
    $("#detail-title").textContent = body.title; $("#detail-author").textContent = `作者 · ${body.author}`;
    $("#detail-date").textContent = `更新 · ${date(body.updatedAt)}`; $("#detail-content").textContent = body.content;
    const cache = response.headers.get("X-Cache") || "UNKNOWN";
    const badge = $("#cache-badge"); badge.textContent = `CACHE · ${cache}`; badge.className = `cache-badge ${cache.toLowerCase()}`;
    await renderArticleActions(body);
    await loadLikes(id);
    els.articleDialog.showModal(); history.replaceState(null, "", `#/article/${id}`);
  } catch (error) { toast(error.message); }
}
async function renderArticleActions(article) {
  const ownsArticle = Boolean(state.user && article.authorUserId && Number(article.authorUserId) === Number(state.user.id));
  $("#edit-button").hidden = !ownsArticle; $("#delete-button").hidden = !ownsArticle;
  const follow = $("#follow-button");
  const canFollow = Boolean(article.authorUserId && (!state.user || Number(article.authorUserId) !== Number(state.user.id)));
  follow.hidden = !canFollow; follow.dataset.userId = article.authorUserId || ""; follow.textContent = "关注作者";
  if (canFollow && state.user) {
    try {
      const { body } = await request(`/api/users/${article.authorUserId}/following`);
      follow.textContent = body.following ? "取消关注" : "关注作者";
    } catch (_) { follow.textContent = "关注作者"; }
  }
}
async function toggleFollow(userId, button) {
  if (!state.user) { openAuth(); return; }
  try {
    const { body } = await request(`/api/users/${userId}/following`, { method: "PUT" });
    button.textContent = body.following ? "取消关注" : "关注作者";
    toast(body.following ? "已关注该作者" : "已取消关注");
    if (els.authDialog.open) await loadPeople();
  } catch (error) { toast(error.message); }
}
async function loadLikes(id) {
  const button = $("#like-button");
  try {
    const { body } = await request(`${API}/${id}/likes`);
    $("#like-count").textContent = body.count;
    button.classList.toggle("liked", body.liked); button.firstChild.textContent = body.liked ? "♥ " : "♡ ";
  } catch (_) { $("#like-count").textContent = "0"; button.classList.remove("liked"); }
}
async function toggleLike() {
  if (!state.article) return;
  if (!localStorage.getItem("blog-token")) { openAuth(); return; }
  try {
    const { body } = await request(`${API}/${state.article.id}/likes`, { method: "PUT" });
    $("#like-count").textContent = body.count;
    $("#like-button").classList.toggle("liked", body.liked);
    $("#like-button").firstChild.textContent = body.liked ? "♥ " : "♡ ";
  } catch (error) { toast(error.message); }
}
function openEditor(article = null) {
  if (!state.user) { openAuth(); return; }
  if (article && Number(article.authorUserId) !== Number(state.user.id)) { toast("只能编辑自己的文章"); return; }
  state.editing = Boolean(article); state.article = article;
  $("#editor-kicker").textContent = article ? `EDIT · VERSION ${article.version}` : "NEW ARTICLE";
  $("#editor-title").textContent = article ? "编辑文章" : "写一篇文章";
  $("#save-button").textContent = article ? "保存修改" : "发布文章";
  $("#title-input").value = article?.title || ""; $("#author-input").value = article?.author || state.user.nickname;
  $("#author-input").readOnly = true;
  $("#content-input").value = article?.content || ""; $("#form-error").textContent = ""; updateCounts();
  if (els.articleDialog.open) els.articleDialog.close();
  els.editorDialog.showModal(); setTimeout(() => $("#title-input").focus(), 50);
}
function updateCounts() {
  $("#title-count").textContent = `${$("#title-input").value.length} / 200`;
  $("#content-count").textContent = `${$("#content-input").value.length} / 12000`;
}
async function saveArticle(event) {
  event.preventDefault();
  if (!state.user) { openAuth(); return; }
  const button = $("#save-button"); button.disabled = true; $("#form-error").textContent = "";
  const input = { title: $("#title-input").value.trim(), author: $("#author-input").value.trim(), content: $("#content-input").value.trim() };
  if (!input.title || !input.author || !input.content) { $("#form-error").textContent = "请完整填写标题、作者和正文"; button.disabled = false; return; }
  try {
    const url = state.editing ? `${API}/${state.article.id}` : API;
    const body = state.editing ? { ...input, version: state.article.version } : input;
    const result = await request(url, { method: state.editing ? "PUT" : "POST", body: JSON.stringify(body) });
    localStorage.setItem("blog-author", input.author); els.editorDialog.close(); toast(state.editing ? "文章已更新" : "文章已发布");
    state.page = 0; await loadArticles(); await openArticle(result.body.id);
  } catch (error) { $("#form-error").textContent = error.message; }
  finally { button.disabled = false; }
}
async function deleteArticle() {
  if (!state.article || !confirm(`确定删除《${state.article.title}》吗？此操作无法撤销。`)) return;
  try {
    await request(`${API}/${state.article.id}`, { method: "DELETE" });
    els.articleDialog.close(); toast("文章已删除"); history.replaceState(null, "", "#/articles"); await loadArticles();
  } catch (error) { toast(error.message); }
}
function closeArticle() { els.articleDialog.close(); history.replaceState(null, "", `#/${state.route}`); }
function renderAuth() {
  const loggedIn = Boolean(state.user);
  $("#auth-guest").hidden = loggedIn; $("#auth-user").hidden = !loggedIn;
  $("#auth-button").textContent = loggedIn ? state.user.nickname : "登录";
  $("#auth-title").textContent = loggedIn ? "用户中心" : state.authMode === "register" ? "注册拾页" : "登录拾页";
  if (loggedIn) {
    $("#user-nickname").textContent = state.user.nickname; $("#user-username").textContent = `@${state.user.username}`;
    $("#user-avatar").textContent = state.user.nickname.slice(0, 1).toUpperCase();
  }
  if (state.article && els.articleDialog.open) renderArticleActions(state.article);
}
function openAuth() { renderAuth(); if (!els.authDialog.open) els.authDialog.showModal(); if (state.user) loadPeople(); }
async function loadPeople() {
  const container = $("#people-list");
  if (!state.user) { container.replaceChildren(); return; }
  container.textContent = "正在加载……";
  try {
    const [{ body: users }, { body: followed }] = await Promise.all([request("/api/users?limit=20"), request("/api/users/following")]);
    const followedIds = new Set(followed.map(user => Number(user.id)));
    const people = users.filter(user => Number(user.id) !== Number(state.user.id));
    const rows = people.map(user => {
      const row = document.createElement("div"); row.className = "person-row";
      const name = document.createElement("span"); name.textContent = `${user.nickname}  @${user.username}`;
      const button = document.createElement("button"); button.type = "button"; button.className = "text-button";
      button.textContent = followedIds.has(Number(user.id)) ? "取消关注" : "关注";
      button.addEventListener("click", () => toggleFollow(user.id, button));
      row.append(name, button); return row;
    });
    container.replaceChildren(...rows);
    if (!rows.length) container.textContent = "暂时没有其他作者";
  } catch (error) { container.textContent = error.message; }
}
async function loadMe() {
  if (!localStorage.getItem("blog-token")) { state.user = null; renderAuth(); return; }
  try { state.user = (await request("/api/auth/me")).body; }
  catch (_) { localStorage.removeItem("blog-token"); state.user = null; }
  renderAuth();
}
function setAuthMode(mode) {
  state.authMode = mode; const registering = mode === "register";
  $("#nickname-label").hidden = !registering; $("#auth-nickname").required = registering;
  $("#auth-title").textContent = registering ? "注册拾页" : "登录拾页";
  $("#auth-submit").textContent = registering ? "注册并登录" : "登录";
  $("#auth-mode-button").textContent = registering ? "已有账号" : "注册新账号";
  $("#auth-error").textContent = "";
}
async function submitAuth(event) {
  event.preventDefault(); const button = $("#auth-submit"); button.disabled = true; $("#auth-error").textContent = "";
  const username = $("#auth-username").value.trim(), password = $("#auth-password").value;
  const input = state.authMode === "register" ? { username, password, nickname: $("#auth-nickname").value.trim() } : { username, password };
  try {
    const { body } = await request(`/api/auth/${state.authMode === "register" ? "register" : "login"}`, { method: "POST", body: JSON.stringify(input) });
    localStorage.setItem("blog-token", body.token); state.user = body.user; renderAuth(); els.authDialog.close(); toast(`欢迎，${body.user.nickname}`);
    if (state.route === "feed") await loadFeed();
  } catch (error) { $("#auth-error").textContent = error.message; }
  finally { button.disabled = false; }
}
async function logout() {
  try { await request("/api/auth/session", { method: "DELETE" }); } catch (_) {}
  localStorage.removeItem("blog-token"); state.user = null; renderAuth(); els.authDialog.close(); toast("已退出登录");
  if (state.route === "feed") loadFeed();
}
async function checkIn() {
  try {
    const { body } = await request("/api/check-ins", { method: "POST" });
    $("#checkin-result").textContent = `签到成功，已连续 ${body.consecutiveDays} 天`;
  } catch (error) { $("#checkin-result").textContent = error.message; }
}
function route() {
  const match = location.hash.match(/^#\/article\/(\d+)$/);
  if (match) { loadArticles().then(() => openArticle(match[1])); return; }
  if (location.hash === "#/hot") loadHot(); else if (location.hash === "#/feed") loadFeed(); else loadArticles();
}

$("#create-button").addEventListener("click", () => openEditor()); $("#hero-create").addEventListener("click", () => openEditor());
document.addEventListener("click", event => {
  if (event.target.closest('[data-action="create"]')) openEditor();
  if (event.target.closest('[data-action="retry"]')) state.route === "hot" ? loadHot() : state.route === "feed" ? loadFeed() : loadArticles();
});
document.querySelectorAll("[data-close]").forEach(button => button.addEventListener("click", closeArticle));
document.querySelectorAll("[data-close-editor]").forEach(button => button.addEventListener("click", () => els.editorDialog.close()));
document.querySelectorAll("[data-close-auth]").forEach(button => button.addEventListener("click", () => els.authDialog.close()));
document.querySelectorAll("[data-nav]").forEach(link => link.addEventListener("click", event => {
  const target = link.dataset.nav;
  if (state.route === target) {
    event.preventDefault();
    target === "hot" ? loadHot() : target === "feed" ? loadFeed() : loadArticles();
  }
  setTimeout(scrollToContent, 80);
}));
$("#edit-button").addEventListener("click", () => openEditor(state.article)); $("#delete-button").addEventListener("click", deleteArticle);
$("#follow-button").addEventListener("click", event => toggleFollow(event.currentTarget.dataset.userId, event.currentTarget));
$("#like-button").addEventListener("click", toggleLike); $("#auth-button").addEventListener("click", openAuth);
$("#auth-mode-button").addEventListener("click", () => setAuthMode(state.authMode === "login" ? "register" : "login"));
$("#logout-button").addEventListener("click", logout); $("#checkin-button").addEventListener("click", checkIn); els.authForm.addEventListener("submit", submitAuth);
$("#title-input").addEventListener("input", updateCounts); $("#content-input").addEventListener("input", updateCounts); els.editorForm.addEventListener("submit", saveArticle);
els.prev.addEventListener("click", () => { if (state.page > 0) { state.page--; loadArticles(); scrollToContent(); } });
els.next.addEventListener("click", () => { state.page++; loadArticles(); scrollToContent(); });
els.articleDialog.addEventListener("click", event => { if (event.target === els.articleDialog) closeArticle(); });
els.editorDialog.addEventListener("click", event => { if (event.target === els.editorDialog) els.editorDialog.close(); });
els.authDialog.addEventListener("click", event => { if (event.target === els.authDialog) els.authDialog.close(); });
els.articleDialog.addEventListener("close", () => { if (location.hash.startsWith("#/article/")) history.replaceState(null, "", `#/${state.route}`); });
window.addEventListener("hashchange", route);
setAuthMode("login"); loadMe(); route();
