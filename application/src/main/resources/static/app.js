'use strict';

const $ = id => document.getElementById(id);
let accessToken = null;
let subscriptions = [];
let listReady = false;
let sessionVersion = 0;
let listVersion = 0;
let messageTimer;
const protectedRequests = new Set();
const messages = {
  INVALID_CREDENTIALS: 'Неверный email или пароль, либо аккаунт недоступен.',
  EMAIL_ALREADY_EXISTS: 'Этот email уже зарегистрирован. Попробуйте войти.',
  SUBSCRIPTION_ALREADY_EXISTS: 'Этот репозиторий уже есть в вашей коллекции.',
  INVALID_SOURCE_URL: 'Добавьте ссылку на GitHub/GitLab-проект или вопрос Stack Overflow без параметров и фрагмента.',
  INVALID_TAGS: 'Можно сохранить до 10 тегов длиной до 32 символов.',
  SUBSCRIPTION_NOT_FOUND: 'Подписка уже удалена или недоступна.',
  TELEGRAM_DISABLED: 'Telegram не настроен на сервере.',
  TELEGRAM_ALREADY_LINKED: 'Telegram уже привязан.',
  LOGIN_UNAVAILABLE: 'Вход временно недоступен. Попробуйте позже.'
};

function notify(text, error = false) {
  clearTimeout(messageTimer);
  $('message').textContent = text;
  $('message').dataset.error = String(error);
  $('message').hidden = !text;
  if (text && !error) messageTimer = setTimeout(() => { $('message').hidden = true; }, 7000);
}

function showAuth(mode, focus = false) {
  const login = mode === 'login';
  $('login-form').hidden = !login;
  $('register-form').hidden = login;
  $('show-login').setAttribute('aria-pressed', String(login));
  $('show-register').setAttribute('aria-pressed', String(!login));
  document.title = login ? 'Вход — Link Tracker' : 'Регистрация — Link Tracker';
  if (focus) $(login ? 'login-email' : 'register-email').focus({preventScroll: true});
}

function resetPasswords() {
  for (const button of document.querySelectorAll('[data-password]')) {
    const input = $(button.dataset.password);
    input.value = '';
    input.type = 'password';
    button.setAttribute('aria-pressed', 'false');
    button.setAttribute('aria-label', 'Показать пароль');
  }
  $('register-confirm').setCustomValidity('');
}

function signOut() {
  accessToken = null;
  sessionVersion++;
  listVersion++;
  for (const controller of protectedRequests) controller.abort();
  protectedRequests.clear();
  subscriptions = [];
  listReady = false;
  $('workspace').hidden = true;
  $('auth-panel').hidden = false;
  $('subscriptions').replaceChildren();
  $('count').hidden = true;
  $('notifications-more').hidden = true;
  $('account-email').textContent = '';
  $('tags-dialog').close();
  $('telegram-open').removeAttribute('href');
  $('telegram-open').hidden = true;
  $('telegram-status').textContent = '';
  $('admin-nav').hidden = true;
  $('admin-page').hidden = true;
  for (const panel of document.querySelectorAll('.workspace-panel')) panel.open = false;
  for (const list of document.querySelectorAll('.workspace-list')) list.replaceChildren();
  $('source-url').value = '';
  $('search').value = '';
  $('sort').value = 'newest';
  $('list-error').hidden = true;
  $('list-loading').hidden = true;
  $('empty').hidden = true;
  $('no-results').hidden = true;
  resetPasswords();
  history.replaceState(null, '', location.pathname + location.search);
  showAuth('login', true);
  window.scrollTo(0, 0);
}

async function api(path, {method = 'GET', body, protectedRequest = false} = {}) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (protectedRequest) headers.Authorization = `Bearer ${accessToken}`;
  const controller = new AbortController();
  const version = sessionVersion;
  if (protectedRequest) protectedRequests.add(controller);
  let timedOut = false;
  const timeout = setTimeout(() => { timedOut = true; controller.abort(); }, 10000);
  try {
    const response = await fetch(path, {
      method, headers, body: body === undefined ? undefined : JSON.stringify(body),
      signal: controller.signal, cache: 'no-store', credentials: 'omit'
    });
    const raw = await response.text();
    if (protectedRequest && version !== sessionVersion) throw Object.assign(new Error(), {cancelled: true});
    let data = {};
    try { data = raw ? JSON.parse(raw) : {}; } catch { /* Handle HTTP errors even without a JSON body. */ }
    if (!response.ok) {
      if (response.status === 401 && protectedRequest) {
        signOut();
        throw new Error('Сеанс завершён или аккаунт недоступен. Войдите снова.');
      }
      if (response.status === 429) {
        const seconds = Number(response.headers.get('Retry-After'));
        throw new Error(seconds > 0
          ? `Слишком много попыток входа. Повторите через ${Math.ceil(seconds / 60)} мин.`
          : 'Слишком много попыток входа. Попробуйте немного позже.');
      }
      throw new Error(messages[data.code] || (response.status === 400
        ? 'Проверьте заполненные поля.' : `Запрос не выполнен (${response.status}). Попробуйте ещё раз.`));
    }
    return data;
  } catch (error) {
    if (error.name === 'AbortError') {
      if (!timedOut) throw Object.assign(new Error(), {cancelled: true});
      throw new Error('Сервер не ответил вовремя. Попробуйте ещё раз.');
    }
    if (error instanceof TypeError) throw new Error('Не удалось связаться с сервером. Проверьте соединение.');
    throw error;
  } finally {
    clearTimeout(timeout);
    protectedRequests.delete(controller);
  }
}

async function busy(form, action, loadingText) {
  if (form.getAttribute('aria-busy') === 'true') return;
  const button = form.querySelector('button[type="submit"]') || form;
  const label = button.querySelector('span');
  const initialLabel = label?.textContent;
  const authForm = form === $('login-form') || form === $('register-form');
  const authSwitches = document.querySelectorAll('[data-auth], #show-login, #show-register');
  button.disabled = true;
  form.setAttribute('aria-busy', 'true');
  if (loadingText && label) label.textContent = loadingText;
  if (authForm) authSwitches.forEach(item => { item.disabled = true; });
  notify('');
  try { await action(); }
  catch (error) { if (!error.cancelled) notify(error.message, true); }
  finally {
    button.disabled = false;
    form.removeAttribute('aria-busy');
    if (label) label.textContent = initialLabel;
    if (authForm) authSwitches.forEach(item => { item.disabled = false; });
  }
}

function icon(name, className = 'icon') {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('class', className);
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  use.setAttribute('href', `#i-${name}`);
  svg.append(use);
  return svg;
}

function element(tag, className, text) {
  const node = document.createElement(tag);
  node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

const providers = {
  GITHUB: {host: 'github.com', label: 'GitHub', icon: 'github', style: 'github'},
  GITLAB: {host: 'gitlab.com', label: 'GitLab', icon: 'gitlab', style: 'gitlab'},
  STACK_OVERFLOW: {host: 'stackoverflow.com', label: 'Stack Overflow', icon: 'stack', style: 'stack'}
};
const sourceCount = new Intl.PluralRules('ru');
const sourceCountLabels = {one: 'источник', few: 'источника', many: 'источников'};
const sourceDate = new Intl.DateTimeFormat('ru-RU', {day: 'numeric', month: 'short', year: 'numeric'});

function appendSourceName(node, type, externalId) {
  const slash = externalId.lastIndexOf('/');
  if ((type === 'GITHUB' || type === 'GITLAB') && slash > 0 && slash < externalId.length - 1) {
    node.append(element('span', 'syntax-namespace', externalId.slice(0, slash)),
      element('span', 'syntax-separator', '/'),
      element('span', 'syntax-name', externalId.slice(slash + 1)));
  } else if (type === 'STACK_OVERFLOW') {
    const hash = element('span', 'syntax-separator', '#');
    hash.setAttribute('aria-hidden', 'true');
    node.append(hash, element('span', 'syntax-number', externalId));
  } else {
    node.textContent = externalId;
  }
}

function repositoryRow(item) {
  const {type, externalId, canonicalUrl} = item.source;
  const provider = providers[type];
  const li = element('li', 'subscription-row');
  const repoIcon = element('span', provider ? 'repo-icon ' + provider.style : 'repo-icon');
  repoIcon.append(icon(provider?.icon || 'link'));
  const info = element('div', 'repo-info');
  const url = safeProviderUrl(canonicalUrl, type);
  const name = element(url ? 'a' : 'span', 'repo-name');
  appendSourceName(name, type, externalId);
  if (url) {
    name.href = url.href;
    name.target = '_blank';
    name.rel = 'noopener noreferrer';
  }
  const meta = element('time', 'repo-date');
  const date = new Date(item.createdAt);
  if (item.createdAt && !Number.isNaN(date.getTime())) {
    meta.textContent = sourceDate.format(date);
    meta.dateTime = date.toISOString();
  }
  const sourceLine = element('div', 'source-line');
  sourceLine.append(name);
  if (provider) sourceLine.append(element('span', 'repo-provider ' + provider.style, provider.label));
  info.append(sourceLine);
  if (item.tags?.length) {
    const tags = element('ul', 'row-tags');
    tags.setAttribute('role', 'list');
    tags.setAttribute('aria-label', 'Теги');
    for (const value of item.tags) {
      const tag = element('li', 'tag');
      const hash = element('span', 'syntax-separator', '#');
      hash.setAttribute('aria-hidden', 'true');
      tag.append(hash, value);
      tags.append(tag);
    }
    info.append(tags);
  }
  const actions = element('div', 'row-actions');
  actions.append(action('Теги', async () => {
    editSubscription = item.id;
    $('tag-input').value = (item.tags || []).join(', ');
    $('tags-error').textContent = '';
    $('tags-dialog').showModal();
    $('tag-input').focus();
  }), action('Удалить', async () => {
    if (!window.confirm('Удалить подписку на ' + externalId + '?')) return;
    await api('/subscriptions/' + item.id, {method: 'DELETE', protectedRequest: true});
    await loadSubscriptions();
    notify('Подписка удалена.');
  }));
  if (url) {
    const external = element('a', 'repo-external');
    external.href = url.href;
    external.target = '_blank';
    external.rel = 'noopener noreferrer';
    external.setAttribute('aria-label', `Открыть ${externalId} в новой вкладке`);
    external.append(icon('external'));
    actions.append(external);
  }
  li.append(meta, repoIcon, info, actions);
  return li;
}

function renderSubscriptions() {
  const query = $('search').value.trim().toLocaleLowerCase('ru');
  const filtered = subscriptions.filter(item => `${item.source.externalId} ${item.source.canonicalUrl} ${(item.tags || []).join(' ')}`.toLocaleLowerCase('ru').includes(query));
  filtered.sort((a, b) => {
    if ($('sort').value === 'name') return a.source.externalId.localeCompare(b.source.externalId);
    const order = (Date.parse(b.createdAt) - Date.parse(a.createdAt)) || (b.id - a.id);
    return $('sort').value === 'oldest' ? -order : order;
  });
  const fragment = document.createDocumentFragment();
  filtered.forEach(item => fragment.append(repositoryRow(item)));
  $('subscriptions').replaceChildren(fragment);
  $('empty').hidden = !listReady || subscriptions.length !== 0;
  $('no-results').hidden = !listReady || subscriptions.length === 0 || filtered.length !== 0;
  $('count').textContent = `${subscriptions.length} ${sourceCountLabels[sourceCount.select(subscriptions.length)]}`;
  $('count').hidden = !listReady;
  $('list-caption').textContent = !listReady ? 'Загрузка ссылок'
    : query ? `Найдено: ${filtered.length} из ${subscriptions.length}`
    : subscriptions.length ? `Ссылок в коллекции: ${subscriptions.length}` : 'Нет ссылок';
}

function showWorkspacePage() {
  if ($('workspace').hidden) return;
  const updates = location.hash === '#updates';
  const admin = location.hash === '#admin' && !$('admin-nav').hidden;
  $('catalog-page').hidden = updates || admin;
  $('updates-page').hidden = !updates;
  $('admin-page').hidden = !admin;
  const pageHash = updates ? '#updates' : admin ? '#admin' : '#links';
  for (const link of document.querySelectorAll('.workspace-nav a')) {
    if (link.hash === pageHash) link.setAttribute('aria-current', 'page');
    else link.removeAttribute('aria-current');
  }
  const title = $(updates ? 'updates-title' : admin ? 'admin-title' : 'collection-title');
  document.title = title.textContent + ' — Link Tracker';
  window.scrollTo(0, 0);
  title.focus({preventScroll: true});
  if (updates) return refreshNotifications();
  if (admin) return busy($('admin-refresh'), () => loadAdmin());
  if (!listReady) return busy($('refresh'), loadSubscriptions);
}

async function loadSubscriptions() {
  const revision = ++listVersion;
  $('list-error').hidden = true;
  if (!listReady) {
    $('list-loading').hidden = false;
    $('empty').hidden = true;
    $('no-results').hidden = true;
  }
  try {
    const items = await api('/subscriptions', {protectedRequest: true});
    if (revision !== listVersion) return;
    subscriptions = items;
    listReady = true;
    renderSubscriptions();
  } catch (error) {
    if (!error.cancelled && accessToken && revision === listVersion && !listReady) {
      $('list-error').hidden = false;
      $('list-caption').textContent = 'Не удалось загрузить ссылки';
    }
    throw error;
  } finally {
    if (revision === listVersion) $('list-loading').hidden = true;
  }
}

for (const button of document.querySelectorAll('[data-auth], #show-login, #show-register')) {
  button.addEventListener('click', () => {
    showAuth(button.dataset.auth || (button.id === 'show-login' ? 'login' : 'register'), true);
    notify('');
  });
}
for (const button of document.querySelectorAll('[data-password]')) {
  button.addEventListener('click', () => {
    const input = $(button.dataset.password);
    const visible = input.type === 'password';
    input.type = visible ? 'text' : 'password';
    button.setAttribute('aria-pressed', String(visible));
    button.setAttribute('aria-label', visible ? 'Скрыть пароль' : 'Показать пароль');
  });
}
function validateConfirmation() {
  $('register-confirm').setCustomValidity($('register-confirm').value && $('register-password').value !== $('register-confirm').value ? 'Пароли не совпадают.' : '');
}
$('register-password').addEventListener('input', validateConfirmation);
$('register-confirm').addEventListener('input', validateConfirmation);
$('register-form').addEventListener('submit', event => {
  event.preventDefault();
  busy(event.currentTarget, async () => {
    const email = $('register-email').value.trim();
    await api('/auth/register', {method: 'POST', body: {email, password: $('register-password').value}});
    resetPasswords();
    $('login-email').value = email;
    showAuth('login', true);
    $('login-password').focus({preventScroll: true});
    notify('Аккаунт создан. Теперь войдите с вашим паролем.');
  }, 'Создаём аккаунт…');
});
$('login-form').addEventListener('submit', event => {
  event.preventDefault();
  busy(event.currentTarget, async () => {
    const data = await api('/auth/login', {method: 'POST', body: {email: $('login-email').value.trim(), password: $('login-password').value}});
    resetPasswords();
    accessToken = data.accessToken;
    const me = await api('/me', {protectedRequest: true});
    $('account-email').textContent = me.email;
    $('account-email').title = me.email;
    $('admin-nav').hidden = !me.roles?.includes('ADMIN');
    $('auth-panel').hidden = true;
    $('workspace').hidden = false;
    await showWorkspacePage();
  }, 'Входим…');
});
$('subscription-form').addEventListener('submit', event => {
  event.preventDefault();
  busy(event.currentTarget, async () => {
    await api('/subscriptions', {method: 'POST', protectedRequest: true, body: {url: $('source-url').value.trim()}});
    $('source-url').value = '';
    $('search').value = '';
    await loadSubscriptions();
    notify('Ссылка добавлена.');
  }, 'Сохраняем…');
});
$('refresh').addEventListener('click', event => busy(event.currentTarget, loadSubscriptions));
$('logout').addEventListener('click', () => { signOut(); notify('Вы вышли из аккаунта.'); });
$('search').addEventListener('input', renderSubscriptions);
$('sort').addEventListener('change', renderSubscriptions);
$('clear-search').addEventListener('click', () => { $('search').value = ''; renderSubscriptions(); $('search').focus(); });
for (const link of document.querySelectorAll('a[href="#add-link"]')) {
  link.addEventListener('click', event => {
    event.preventDefault();
    $('add-link').scrollIntoView({block: 'start'});
    $('source-url').focus({preventScroll: true});
  });
}
window.addEventListener('hashchange', showWorkspacePage);
const help = $('help-dialog');
for (const button of document.querySelectorAll('[data-help]')) button.addEventListener('click', () => help.showModal());
$('close-help').addEventListener('click', () => help.close());
help.addEventListener('click', event => {
  const rect = help.getBoundingClientRect();
  if (event.target === help && (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom)) help.close();
});

function action(label, onClick) {
  const button = element('button', 'text-action', label);
  button.type = 'button';
  button.addEventListener('click', () => busy(button, onClick));
  return button;
}

function safeProviderUrl(rawUrl, type) {
  try {
    const url = new URL(rawUrl);
    if (url.protocol === 'https:' && url.hostname === providers[type]?.host && !url.port && !url.username && !url.password) return url;
  } catch { /* A malformed URL is rendered as text. */ }
  return null;
}

function providerLink(title, rawUrl, type) {
  const url = safeProviderUrl(rawUrl, type);
  if (!url) return element('span', '', title);
  const link = element('a', 'repo-name', title);
  link.href = url.href;
  link.target = '_blank';
  link.rel = 'noopener noreferrer';
  return link;
}

function emptyRow(list, message) {
  list.replaceChildren(element('li', '', message));
}

const notificationLabels = {
  COMMIT_ADDED: 'Новый коммит', ISSUE_CREATED: 'Новая задача', ISSUE_CLOSED: 'Задача закрыта',
  ISSUE_REOPENED: 'Задача открыта снова', ISSUE_UPDATED: 'Задача обновлена',
  PULL_REQUEST_CREATED: 'Новый pull request', PULL_REQUEST_MERGED: 'Pull request влит',
  PULL_REQUEST_CLOSED: 'Pull request закрыт', PULL_REQUEST_UPDATED: 'Pull request обновлён', PULL_REQUEST_REOPENED: 'Pull request открыт снова',
  MERGE_REQUEST_CREATED: 'Новый merge request', MERGE_REQUEST_MERGED: 'Merge request влит',
  MERGE_REQUEST_CLOSED: 'Merge request закрыт', MERGE_REQUEST_UPDATED: 'Merge request обновлён', MERGE_REQUEST_REOPENED: 'Merge request открыт снова',
  RELEASE_PUBLISHED: 'Опубликован релиз', QUESTION_UPDATED: 'Вопрос обновлён',
  ANSWER_CREATED: 'Новый ответ', ANSWER_UPDATED: 'Ответ обновлён', ANSWER_ACCEPTED: 'Ответ принят',
  COMMENT_CREATED: 'Новый комментарий', COMMENT_UPDATED: 'Комментарий обновлён'
};
const telegramDelivery = {
  SKIPPED: 'Только в кабинете', PENDING: 'Ожидает отправки в Telegram',
  SENDING: 'Отправляется в Telegram', SENT: 'Отправлено в Telegram',
  FAILED: 'Не отправлено в Telegram', UNCERTAIN: 'Подтверждение Telegram не получено'
};

let notificationsCursor = null;
let notificationsVersion = 0;
async function loadNotifications(more = false) {
  const revision = ++notificationsVersion;
  const list = $('notifications-list');
  const page = await api('/notifications?limit=30' + (more && notificationsCursor ? '&before=' + notificationsCursor : ''),
    {protectedRequest: true});
  if (revision !== notificationsVersion) return;
  if (!more) list.replaceChildren();
  if (!more && !page.length) emptyRow(list, 'Пока нет уведомлений.');
  for (const item of page) {
    const row = element('li');
    row.append(element('strong', '', (notificationLabels[item.kind] || 'Изменение источника') + ': '),
      providerLink(item.title, item.url, item.sourceType),
      element('small', '', new Date(item.createdAt).toLocaleString('ru-RU') + ' · ' + (telegramDelivery[item.telegramStatus] || '')));
    list.append(row);
  }
  notificationsCursor = page.at(-1)?.id ?? null;
  $('notifications-more').hidden = page.length < 30;
}

function refreshNotifications() {
  return busy($('notifications-refresh'), () => loadNotifications(), 'Загрузка…');
}

async function loadTelegram() {
  const status = await api('/telegram', {protectedRequest: true});
  $('telegram-link').hidden = !status.enabled || status.linked;
  if (status.linked || !status.enabled) $('telegram-open').hidden = true;
  $('telegram-status').textContent = status.linked ? 'Telegram привязан.'
    : status.enabled ? 'Создайте ссылку, откройте бота и нажмите «Запустить».' : 'Telegram не настроен на сервере.';
}

async function loadRecommendations() {
  const list = $('recommendations-list');
  const recommendations = await api('/recommendations', {protectedRequest: true});
  list.replaceChildren();
  if (!recommendations.length) emptyRow(list, 'Подходящих источников пока нет.');
  for (const {source, topics, score} of recommendations) {
    const row = element('li');
    row.append(providerLink(source.externalId, source.canonicalUrl, source.type), action('Подписаться', async () => {
      await api('/subscriptions', {method: 'POST', protectedRequest: true, body: {url: source.canonicalUrl}});
      await Promise.all([loadSubscriptions(), loadRecommendations()]);
      notify('Ссылка добавлена.');
    }), element('small', '', 'Общих тегов: ' + score));
    const matches = element('div', 'recommendation-topics');
    for (const topic of topics) matches.append(element('span', 'recommendation-topic', '#' + topic));
    row.append(matches);
    list.append(row);
  }
}

let adminCursor = 0;
let adminVersion = 0;
async function loadAdmin(more = false) {
  const revision = ++adminVersion;
  const view = $('admin-view').value;
  const list = $('admin-list');
  if (!more) {
    emptyRow(list, 'Загрузка…');
    $('admin-more').hidden = true;
  }
  let rows;
  try {
    rows = await api('/admin/' + view + '?limit=50&after=' + (more ? adminCursor : 0), {protectedRequest: true});
  } catch (error) {
    if (!more && accessToken && !error.cancelled && revision === adminVersion) emptyRow(list, 'Не удалось загрузить данные.');
    throw error;
  }
  if (revision !== adminVersion) return;
  if (!more) list.replaceChildren();
  if (!more && !rows.length) emptyRow(list, 'Нет записей.');
  for (const row of rows) {
    const item = element('li', 'admin-row');
    item.append(element('span', 'admin-id', '#' + row.id));
    const title = view === 'users' ? element('strong', '', row.email)
      : view === 'sources' ? providerLink(row.external_id, row.canonical_url, row.type)
      : element('strong', '', 'Пользователь #' + row.user_id + ' · Источник #' + row.source_id);
    const detail = view === 'users' ? ({ACTIVE: 'Активен', DISABLED: 'Отключён'}[row.status] || row.status)
      : view === 'sources' ? ({GITHUB: 'GitHub', GITLAB: 'GitLab', STACK_OVERFLOW: 'Stack Overflow'}[row.type] || row.type)
      : new Date(row.created_at).toLocaleDateString('ru-RU');
    item.append(title, element('span', 'admin-meta', detail));
    list.append(item);
  }
  adminCursor = rows.at(-1)?.id ?? 0;
  $('admin-more').hidden = rows.length < 50;
}

let editSubscription = null;
$('tags-close').addEventListener('click', () => $('tags-dialog').close());
$('tags-form').addEventListener('submit', event => {
  event.preventDefault();
  busy(event.currentTarget, async () => {
    const tags = $('tag-input').value.split(',').map(tag => tag.trim()).filter(Boolean);
    $('tags-error').textContent = '';
    try {
      await api('/subscriptions/' + editSubscription + '/tags', {method: 'PUT', body: {tags}, protectedRequest: true});
    } catch (error) {
      if (!error.cancelled && $('tags-dialog').open) $('tags-error').textContent = error.message;
      return;
    }
    $('tags-dialog').close();
    await loadSubscriptions();
    notify('Теги сохранены.');
  });
});
for (const [panel, button, load] of [
  ['telegram-panel', 'telegram-refresh', loadTelegram],
  ['recommendations-panel', 'recommendations-refresh', loadRecommendations]
]) {
  const refresh = $(button);
  refresh.addEventListener('click', () => busy(refresh, () => load()));
  $(panel).addEventListener('toggle', () => {
    if (accessToken && $(panel).open && !$(panel).hidden) busy(refresh, () => load());
  });
}
$('notifications-refresh').addEventListener('click', refreshNotifications);
$('notifications-more').addEventListener('click', event => busy(event.currentTarget, () => loadNotifications(true)));
$('admin-more').addEventListener('click', event => busy(event.currentTarget, () => loadAdmin(true)));
$('admin-refresh').addEventListener('click', event => busy(event.currentTarget, () => loadAdmin()));
$('admin-view').addEventListener('change', event => busy(event.currentTarget, () => loadAdmin()));
$('telegram-link').addEventListener('click', event => busy(event.currentTarget, async () => {
  const data = await api('/telegram/link', {method: 'POST', protectedRequest: true});
  const link = new URL(data.url);
  if (link.origin !== 'https://t.me' || link.username || link.password) throw new Error('Ссылка Telegram недоступна.');
  $('telegram-open').href = link.href;
  $('telegram-open').hidden = false;
  $('telegram-status').textContent = 'Ссылка действует до ' + new Date(data.expiresAt).toLocaleTimeString('ru-RU') + '.';
}));
// Reuse the header artwork for the browser tab icon.
const brandMark = $('i-brand');
const favicon = document.createElementNS(brandMark.namespaceURI, 'svg');
favicon.setAttribute('viewBox', brandMark.getAttribute('viewBox'));
for (const shape of brandMark.children) favicon.append(shape.cloneNode(true));
$('site-icon').href = 'data:image/svg+xml,' + encodeURIComponent(new XMLSerializer().serializeToString(favicon));

// An authentication token lives only in this page's memory, never in web storage.
showAuth('login');
