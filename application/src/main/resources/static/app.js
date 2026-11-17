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
  $('count').textContent = '0';
  $('account-email').textContent = '';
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

function repositoryRow(item) {
  const li = element('li', 'subscription-row');
  const repoIcon = element('span', 'repo-icon');
  repoIcon.append(icon(item.source.type === 'GITHUB' ? 'github' : 'link'));
  const info = element('div', 'repo-info');
  // Server strings are always text, never HTML. Only the matching provider host over HTTPS is navigable.
  let url;
  try {
    const parsed = new URL(item.source.canonicalUrl);
    const host = {GITHUB: 'github.com', GITLAB: 'gitlab.com', STACK_OVERFLOW: 'stackoverflow.com'}[item.source.type];
    if (parsed.protocol === 'https:' && parsed.hostname === host && !parsed.port && !parsed.username && !parsed.password) url = parsed;
  } catch { /* A malformed URL still renders safely as a non-clickable name. */ }
  const name = element(url ? 'a' : 'span', 'repo-name', item.source.externalId);
  if (url) {
    name.href = url.href;
    name.target = '_blank';
    name.rel = 'noopener noreferrer';
  }
  const meta = element('time', 'repo-date');
  const date = new Date(item.createdAt);
  const dateText = Number.isNaN(date.getTime()) ? '' : date.toLocaleDateString('ru-RU', {day: 'numeric', month: 'short', year: 'numeric'});
  meta.textContent = `${{GITHUB: 'GitHub', GITLAB: 'GitLab', STACK_OVERFLOW: 'Stack Overflow'}[item.source.type] || ''}${dateText ? ' · ' + dateText : ''}`;
  if (dateText) meta.dateTime = date.toISOString();
  info.append(name);
  li.append(repoIcon, info, meta);
  if (url) {
    const external = element('a', 'repo-external');
    external.href = url.href;
    external.target = '_blank';
    external.rel = 'noopener noreferrer';
    external.setAttribute('aria-label', `Открыть ${item.source.externalId} в новой вкладке`);
    external.append(icon('external'));
    li.append(external);
  }
  return li;
}

function renderSubscriptions() {
  const query = $('search').value.trim().toLocaleLowerCase('ru');
  const filtered = subscriptions.filter(item => `${item.source.externalId} ${item.source.canonicalUrl}`.toLocaleLowerCase('ru').includes(query));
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
  $('count').textContent = String(subscriptions.length);
  $('list-caption').textContent = !listReady ? 'Загрузка ссылок'
    : query ? `Найдено: ${filtered.length} из ${subscriptions.length}`
    : subscriptions.length ? `Ссылок в коллекции: ${subscriptions.length}` : 'Нет ссылок';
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
    $('auth-panel').hidden = true;
    $('workspace').hidden = false;
    document.title = 'Мои ссылки — Link Tracker';
    window.scrollTo(0, 0);
    $('collection-title').setAttribute('tabindex', '-1');
    $('collection-title').focus({preventScroll: true});
    await loadSubscriptions();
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
const help = $('help-dialog');
for (const button of document.querySelectorAll('[data-help]')) button.addEventListener('click', () => help.showModal());
$('close-help').addEventListener('click', () => help.close());
help.addEventListener('click', event => {
  const rect = help.getBoundingClientRect();
  if (event.target === help && (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom)) help.close();
});
// An authentication token lives only in this page's memory, never in web storage.
showAuth('login');
