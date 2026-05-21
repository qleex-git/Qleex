// Quick-and-dirty Thymeleaf substitution for visual preview generation.
// Reads templates/email-rx/<name>.html and writes
// build/email-previews/<name>__v2k-preview.html with Thymeleaf markers
// replaced by sample values.
//
// NOT a Thymeleaf engine — only handles literal [[${var}]] and [[#{key}]] markers
// and skips th:if/th:href/th:block. Good enough for visual diffing in a browser.

import { readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';

const root = resolve(process.cwd());

// Common footer / receipt vars present in every template (LegalFooter etc.).
const commonVars = {
  subject: 'Qleex',
  reasonForReceipt: 'Вы получили это письмо, потому что был запрошен код входа на Qleex.',
  manageUrl: 'https://qleex.com/notifications/preferences',
  manageLabel: 'Настроить уведомления',
  legalEntityName: 'ООО «Кликс»',
  legalEntityInn: '7723456789',
  legalEntityOgrn: '1167746543210',
  legalEntityAddress: 'Россия, 125009, Москва, ул. Тверская, д. 1, оф. 12',
  supportEmail: 'support@qleex.com',
  privacyUrl: 'https://qleex.com/legal/privacy',
  termsUrl: 'https://qleex.com/legal/terms',
  accountEmail: 'a***@gmail.com',
  changePasswordUrl: 'https://qleex.com/account/security/password',
  blockDeviceUrl: 'https://qleex.com/account/security/devices',
  deviceLabel: 'iPhone · Москва · 21 мая 2026, 14:32',
};

const commonI18n = {
  'security.when': 'Когда',
  'security.from': 'Откуда',
  'security.device': 'Устройство',
  'security.location': 'Местоположение',
  'security.unlockAt': 'Разблокировка',
  'security.changedTo': 'Новый адрес',
  'security.revertExpires': 'Срок отмены до',
  'footer.privacy': 'Конфиденциальность',
  'footer.terms': 'Пользовательское соглашение',
};

const templates = {
  'otp-login': {
    vars: {
      ...commonVars,
      code: '634892',
      ttlText: 'Код действителен в течение 5 минут',
      previewText: 'Код 634892. Действителен 5 минут. Никому не сообщайте.',
      magicLinkUrl: 'https://qleex.com/auth/magic?token=tok_2a4f7b',
      magicLinkLabel: 'Войти одним кликом',
    },
    i18n: {
      ...commonI18n,
      'otpLogin.smallCapsLabel': 'Код входа',
      'otpLogin.heading': 'Войдите в Qleex',
      'otpLogin.forAccount': 'Для аккаунта',
      'otpLogin.orEnterCode': 'или введите код выше в окно входа на Qleex',
      'otpLogin.antiPhishingTitle': 'Никому не сообщайте этот код.',
      'otpLogin.antiPhishingBody':
        'Сотрудники Qleex никогда не запрашивают код по телефону, в чате или в соцсетях.',
      'otpLogin.didNotRequest': 'Если вы не запрашивали код — просто проигнорируйте письмо.',
      'otpLogin.notYou': 'Не вы?',
      'otpLogin.changePassword': 'Сменить пароль',
      'otpLogin.blockDevice': 'Заблокировать устройство',
    },
  },
  'magic-link-login': {
    vars: {
      ...commonVars,
      loginUrl: 'https://qleex.com/auth/magic?token=tok_2a4f7b9e1d6c4f',
      ctaLabel: 'Войти одним кликом',
      ttlText: 'Ссылка действует 10 минут. После — запросите новую.',
      previewText: 'Войдите в Qleex одним кликом. Ссылка действует 10 минут.',
    },
    i18n: {
      ...commonI18n,
      'magicLinkLogin.smallCapsLabel': 'Вход в один клик',
      'magicLinkLogin.heading': 'Войдите в Qleex',
      'magicLinkLogin.forAccount': 'Для аккаунта',
      'magicLinkLogin.antiPhishingTitle': 'Никому не пересылайте эту ссылку.',
      'magicLinkLogin.antiPhishingBody':
        'Сотрудники Qleex никогда не просят переслать ссылку для входа. Если вы получили это письмо случайно — просто закройте его.',
      'magicLinkLogin.notYou': 'Не вы?',
      'magicLinkLogin.changePassword': 'Сменить пароль',
      'magicLinkLogin.blockDevice': 'Заблокировать устройство',
    },
  },
  'new-device-login': {
    vars: {
      ...commonVars,
      deviceLabel: 'Safari · macOS 14',
      locationLabel: 'Москва, Россия',
      signInAt: '21 мая 2026, 14:32',
      ctaUrl: 'https://qleex.com/account/recovery?reason=new-device',
      ctaLabel: 'Это был не я',
      previewText: 'Кто-то вошёл в ваш аккаунт с нового устройства.',
    },
    i18n: {
      ...commonI18n,
      'newDeviceLogin.smallCapsLabel': 'Вход с нового устройства',
      'newDeviceLogin.heading': 'Новый вход в аккаунт',
      'newDeviceLogin.forAccount': 'Аккаунт',
      'newDeviceLogin.antiPhishingTitle': 'Если это были не вы — действуйте сейчас.',
      'newDeviceLogin.antiPhishingBody':
        'Нажмите кнопку выше, чтобы немедленно закрыть все сессии и сбросить пароль. Сотрудники Qleex никогда не запрашивают пароль по телефону или в чате.',
      'newDeviceLogin.notYou': 'Это не я.',
      'newDeviceLogin.changePassword': 'Сменить пароль',
      'newDeviceLogin.blockDevice': 'Заблокировать устройство',
    },
  },
  'password-changed': {
    vars: {
      ...commonVars,
      changedAt: '21 мая 2026, 14:32 MSK',
      requesterContext: 'Москва · Safari · macOS 14',
      ctaUrl: 'https://qleex.com/account/recovery?reason=password-changed',
      ctaLabel: 'Восстановить доступ',
      previewText: 'Пароль на вашем аккаунте Qleex был изменён.',
    },
    i18n: {
      ...commonI18n,
      'passwordChanged.smallCapsLabel': 'Пароль изменён',
      'passwordChanged.heading': 'Ваш пароль был изменён',
      'passwordChanged.forAccount': 'Аккаунт',
      'passwordChanged.antiPhishingTitle': 'Если это были не вы — действуйте сейчас.',
      'passwordChanged.antiPhishingBody':
        'Нажмите кнопку выше, чтобы восстановить доступ. Все активные сессии будут закрыты, а вы сможете задать новый пароль.',
      'passwordChanged.notYou': 'Это не я.',
      'passwordChanged.changePassword': 'Сменить пароль',
      'passwordChanged.blockDevice': 'Заблокировать устройство',
    },
  },
  'email-change-alert': {
    vars: {
      ...commonVars,
      maskedNewEmail: 'n***@example.com',
      revertExpiresAt: '22 мая 2026, 14:32 MSK',
      ctaUrl: 'https://qleex.com/account/email/revert?t=tok_revert',
      ctaLabel: 'Отменить смену email',
      previewText: 'Email на вашем аккаунте изменён. Отменить можно в течение 24 часов.',
    },
    i18n: {
      ...commonI18n,
      'emailChangeAlert.smallCapsLabel': 'Смена email',
      'emailChangeAlert.heading': 'Email на аккаунте изменён',
      'emailChangeAlert.antiPhishingTitle': 'Если это были не вы — отмените смену сейчас.',
      'emailChangeAlert.antiPhishingBody':
        'После истечения срока отмены вернуть прежний email можно будет только через поддержку. Сотрудники Qleex никогда не просят сменить email в переписке.',
      'emailChangeAlert.notYou': 'Это не я.',
      'emailChangeAlert.changePassword': 'Сменить пароль',
      'emailChangeAlert.blockDevice': 'Заблокировать устройство',
    },
  },
  'email-change-verify': {
    vars: {
      ...commonVars,
      code: '208417',
      ttlText: 'Код действителен в течение 10 минут',
      previewText: 'Код 208417. Действителен 10 минут. Никому не сообщайте.',
      accountEmail: 'n***@example.com',
    },
    i18n: {
      ...commonI18n,
      'emailChangeVerify.smallCapsLabel': 'Подтверждение email',
      'emailChangeVerify.heading': 'Подтвердите новый email',
      'emailChangeVerify.forAccount': 'Для аккаунта',
      'emailChangeVerify.antiPhishingTitle': 'Никому не сообщайте этот код.',
      'emailChangeVerify.antiPhishingBody':
        'Сотрудники Qleex никогда не запрашивают код по телефону, в чате или в соцсетях.',
    },
  },
};

const filter = process.argv[2]; // optional: render only one template by name

let rendered = 0;
for (const [name, { vars, i18n }] of Object.entries(templates)) {
  if (filter && filter !== name) continue;

  const inputPath = resolve(root, `src/main/resources/templates/email-rx/${name}.html`);
  const outputPath = resolve(root, `build/email-previews/${name}__v2k-preview.html`);

  let html;
  try {
    html = readFileSync(inputPath, 'utf8');
  } catch (e) {
    process.stderr.write(`! missing ${inputPath}: ${e.message}\n`);
    continue;
  }

  // Substitute [[${var}]] markers
  html = html.replace(/\[\[\$\{(\w+)\}\]\]/g, (_, vname) =>
    Object.hasOwn(vars, vname) ? vars[vname] : `??${vname}??`,
  );

  // Substitute [[#{key}]] markers
  html = html.replace(/\[\[#\{([\w.]+)\}\]\]/g, (_, key) =>
    Object.hasOwn(i18n, key) ? i18n[key] : `??${key}??`,
  );

  // Strip th:if attributes (always render Show blocks)
  html = html.replace(/\s+th:if="[^"]*"/g, '');
  html = html.replace(/\s+th:(href|src)="[^"]*"/g, '');
  html = html.replace(/<th:block[^>]*>/g, '').replace(/<\/th:block>/g, '');
  html = html.replace(/\s+th:text="[^"]*"/g, '');

  writeFileSync(outputPath, html, 'utf8');
  process.stdout.write(`wrote ${outputPath}\n`);
  rendered++;
}

process.stdout.write(`\n${rendered} preview(s) rendered.\n`);
