#!/usr/bin/env node
// Render Thymeleaf-compiled email templates into standalone preview HTML files
// for visual review of the v2k motif roll-out (ADR 0012).
//
// NOT a Thymeleaf engine — handles:
//   - [[${var}]]   bridge ${} markers     → substitute from per-template `vars`
//   - [[#{key}]]   bridge #{} markers     → substitute from auto-loaded i18n
//   - [(${var})]   bridge Raw markers     → substitute (no escaping)
//   - th:each      iteration block        → repeat with sample list
//   - th:if/th:href/th:src/th:text/<th:block> → stripped (always render Show)
//
// i18n source: `src/main/resources/messages/email/email.properties`
//            + `src/main/resources/messages/email/email_<lang>.properties`
// (auto-merged, lang fallback to default = English).
//
// Usage:
//   node scripts/preview-render-thymeleaf.mjs                       # render all, lang=ru
//   node scripts/preview-render-thymeleaf.mjs booking-confirmed     # one template, lang=ru
//   node scripts/preview-render-thymeleaf.mjs --lang=en             # render all, lang=en
//   node scripts/preview-render-thymeleaf.mjs --lang=en booking-confirmed
//   node scripts/preview-render-thymeleaf.mjs --all                 # render all in both langs
//
// Output: build/email-previews/<name>__v2k-preview[__<lang>].html
//   The __<lang> suffix is omitted when lang=ru (default) to preserve existing
//   filename convention.

import { readFileSync, writeFileSync, readdirSync } from 'node:fs';
import { resolve, basename } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = resolve(fileURLToPath(import.meta.url), '..');
const root = resolve(here, '..');
const messagesDir = resolve(root, 'src/main/resources/messages/email');
const templatesDir = resolve(root, 'src/main/resources/templates/email-rx');
const outDir = resolve(root, 'build/email-previews');

// ─── i18n loader ────────────────────────────────────────────────────────────

/** Parse Java .properties. Returns {key: value}. Skips comments and blank lines. */
function loadPropsFile(path) {
  const map = {};
  let text;
  try {
    text = readFileSync(path, 'utf8');
  } catch {
    return map;
  }
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#') || line.startsWith('!')) continue;
    const eq = line.indexOf('=');
    if (eq < 0) continue;
    const key = line.slice(0, eq).trim();
    const value = line.slice(eq + 1).trim();
    map[key] = value;
  }
  return map;
}

/**
 * Merge i18n from default (EN) + lang-specific. Loads BOTH email.properties
 * AND legal.properties — the latter feeds the shared LegalFooter component
 * (footer.privacy, footer.terms).
 */
function loadI18n(lang) {
  const emailDefaults = loadPropsFile(resolve(messagesDir, 'email.properties'));
  const legalDefaults = loadPropsFile(resolve(messagesDir, 'legal.properties'));
  if (lang === 'en') return { ...emailDefaults, ...legalDefaults };
  const emailLocalised = loadPropsFile(resolve(messagesDir, `email_${lang}.properties`));
  const legalLocalised = loadPropsFile(resolve(messagesDir, `legal_${lang}.properties`));
  return { ...emailDefaults, ...legalDefaults, ...emailLocalised, ...legalLocalised };
}

// ─── footer / receipt vars present in every template (LegalFooter etc.) ────

const commonVars = {
  subject: 'Qleex',
  previewText: 'Qleex',
  reasonForReceipt: 'Вы получили это письмо, потому что у вас активен аккаунт в Qleex.',
  manageUrl: 'https://qleex.com/notifications/preferences',
  manageLabel: 'Настроить уведомления',
  legalEntityName: 'ООО «Кликс»',
  legalEntityInn: '7723456789',
  legalEntityOgrn: '1167746543210',
  legalEntityAddress: 'Россия, 125009, Москва, ул. Тверская, д. 1, оф. 12',
  supportEmail: 'support@qleex.com',
  privacyUrl: 'https://qleex.com/legal/privacy',
  termsUrl: 'https://qleex.com/legal/terms',
};

const commonVarsEn = {
  ...commonVars,
  reasonForReceipt: 'You received this email because your Qleex account is active.',
  manageLabel: 'Notification preferences',
  legalEntityName: 'Qleex LLC',
  legalEntityAddress: '12 Tverskaya St, Moscow, 125009, Russia',
};

const SAMPLE_DATE_RU = '23 мая 2026, 14:30 MSK';
const SAMPLE_DATE_EN = 'May 23, 2026 at 2:30 PM MSK';
const SAMPLE_SERVICE_RU = 'Маникюр + покрытие гель-лак';
const SAMPLE_SERVICE_EN = 'Manicure + gel polish';
const SAMPLE_MASTER = 'Анна Соколова';
const SAMPLE_MASTER_EN = 'Anna Sokolova';
const SAMPLE_CLIENT = 'Екатерина М.';
const SAMPLE_CLIENT_EN = 'Ekaterina M.';

// ─── per-template sample vars (locale-agnostic where possible) ──────────────

/**
 * @param {string} lang
 * @returns {Record<string, {vars: Record<string, string>, iter?: Record<string, any[]>}>}
 */
function buildTemplates(lang) {
  const ru = lang === 'ru';
  const base = ru ? commonVars : commonVarsEn;
  const date = ru ? SAMPLE_DATE_RU : SAMPLE_DATE_EN;
  const service = ru ? SAMPLE_SERVICE_RU : SAMPLE_SERVICE_EN;
  const master = ru ? SAMPLE_MASTER : SAMPLE_MASTER_EN;
  const client = ru ? SAMPLE_CLIENT : SAMPLE_CLIENT_EN;

  return {
    // ── Phase 1-3: security ────────────────────────────────────────────────
    'otp-login': {
      vars: {
        ...base,
        code: '634892',
        accountEmail: 'a***@gmail.com',
        ttlText: ru ? 'Код действителен в течение 5 минут' : 'Code valid for 5 minutes',
        previewText: ru
          ? 'Код 634892. Действителен 5 минут. Никому не сообщайте.'
          : 'Code 634892. Valid for 5 minutes. Do not share with anyone.',
        deviceLabel: ru
          ? 'iPhone · Москва · 22 мая 2026, 14:32'
          : 'iPhone · Moscow · May 22, 2026 2:32 PM',
        magicLinkUrl: 'https://qleex.com/auth/magic?token=tok_2a4f7b',
        magicLinkLabel: ru ? 'Войти одним кликом' : 'Sign in with one click',
        changePasswordUrl: 'https://qleex.com/account/security/password',
        blockDeviceUrl: 'https://qleex.com/account/security/devices',
      },
    },
    'magic-link-login': {
      vars: {
        ...base,
        accountEmail: 'a***@gmail.com',
        loginUrl: 'https://qleex.com/auth/magic?token=tok_2a4f7b9e1d6c4f',
        ctaLabel: ru ? 'Войти одним кликом' : 'Sign in with one click',
        ttlText: ru
          ? 'Ссылка действует 10 минут. После — запросите новую.'
          : 'Link valid for 10 minutes. After that, request a new one.',
        previewText: ru
          ? 'Войдите в Qleex одним кликом. Ссылка действует 10 минут.'
          : 'Sign in to Qleex with one click. Link valid 10 minutes.',
        deviceLabel: ru ? 'Safari · macOS 14' : 'Safari · macOS 14',
        changePasswordUrl: 'https://qleex.com/account/security/password',
        blockDeviceUrl: 'https://qleex.com/account/security/devices',
      },
    },
    'new-device-login': {
      vars: {
        ...base,
        accountEmail: 'a***@gmail.com',
        deviceLabel: 'Safari · macOS 14',
        locationLabel: ru ? 'Москва, Россия' : 'Moscow, Russia',
        signInAt: date,
        ctaUrl: 'https://qleex.com/account/recovery?reason=new-device',
        ctaLabel: ru ? 'Это был не я' : "Wasn't me",
        previewText: ru
          ? 'Кто-то вошёл в ваш аккаунт с нового устройства.'
          : 'Someone signed in to your account from a new device.',
        changePasswordUrl: 'https://qleex.com/account/security/password',
        blockDeviceUrl: 'https://qleex.com/account/security/devices',
      },
    },
    'password-changed': {
      vars: {
        ...base,
        accountEmail: 'a***@gmail.com',
        changedAt: date,
        deviceLabel: ru ? 'Москва · Safari · macOS 14' : 'Moscow · Safari · macOS 14',
        requesterContext: ru ? 'Москва · Safari · macOS 14' : 'Moscow · Safari · macOS 14',
        ctaUrl: 'https://qleex.com/account/recovery?reason=password-changed',
        ctaLabel: ru ? 'Восстановить доступ' : 'Recover access',
        previewText: ru
          ? 'Пароль на вашем аккаунте Qleex был изменён.'
          : 'Your Qleex account password was changed.',
        changePasswordUrl: 'https://qleex.com/account/security/password',
        blockDeviceUrl: 'https://qleex.com/account/security/devices',
      },
    },
    'email-change-alert': {
      vars: {
        ...base,
        maskedNewEmail: 'n***@example.com',
        revertExpiresAt: ru ? '24 мая 2026, 14:32 MSK' : 'May 24, 2026 2:32 PM MSK',
        ctaUrl: 'https://qleex.com/account/email/revert?t=tok_revert',
        ctaLabel: ru ? 'Отменить смену email' : 'Cancel email change',
        previewText: ru
          ? 'Email на вашем аккаунте изменён. Отменить можно в течение 24 часов.'
          : 'Email on your account was changed. You can cancel within 24 hours.',
        deviceLabel: ru ? 'Safari · macOS 14' : 'Safari · macOS 14',
        changePasswordUrl: 'https://qleex.com/account/security/password',
        blockDeviceUrl: 'https://qleex.com/account/security/devices',
      },
    },
    'email-change-verify': {
      vars: {
        ...base,
        code: '208417',
        accountEmail: 'n***@example.com',
        deviceLabel: ru ? 'Safari · macOS 14' : 'Safari · macOS 14',
        ttlText: ru ? 'Код действителен в течение 10 минут' : 'Code valid for 10 minutes',
        previewText: ru
          ? 'Код 208417. Действителен 10 минут. Никому не сообщайте.'
          : 'Code 208417. Valid for 10 minutes. Do not share.',
      },
    },

    // ── Phase 4: booking lifecycle ─────────────────────────────────────────
    'booking-confirmed': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: master,
        startsAt: date,
        ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
        ctaLabel: ru ? 'Открыть бронь' : 'View booking',
        previewText: ru
          ? `${master} подтвердила вашу запись на ${date}.`
          : `${master} confirmed your booking for ${date}.`,
      },
    },
    'booking-created': {
      vars: {
        ...base,
        serviceName: service,
        clientDisplayName: client,
        startsAt: date,
        ctaUrl: 'https://qleex.com/master/bookings/b_3f8a',
        ctaLabel: ru ? 'Подтвердить запись' : 'Confirm booking',
        heading: ru ? 'Вам записались' : 'A new booking',
        intro: ru
          ? 'Клиент только что забронировал слот. Подтвердите запись или предложите другое время.'
          : 'A client just booked a slot. Confirm the booking or suggest another time.',
        previewText: ru
          ? `Новая запись от клиента на ${date}.`
          : `New booking from a client for ${date}.`,
      },
    },
    'booking-cancelled': {
      vars: {
        ...base,
        serviceName: service,
        startsAt: date,
        cancelledByText: ru ? 'Запись отменена клиентом.' : 'Cancelled by the client.',
        ctaUrl: 'https://qleex.com/app/bookings',
        ctaLabel: ru ? 'Мои записи' : 'My bookings',
        heading: ru ? 'Бронь отменена' : 'Booking cancelled',
        intro: ru
          ? 'Запись больше не активна. Если это сделал не тот, кого вы ожидали — свяжитесь с поддержкой.'
          : 'The booking is no longer active. If this was unexpected, contact support.',
        previewText: ru ? 'Запись отменена.' : 'Booking cancelled.',
      },
    },
    'booking-completed': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: master,
        ctaUrl: 'https://qleex.com/app/bookings/b_3f8a/review',
        ctaLabel: ru ? 'Оставить отзыв' : 'Leave a review',
        heading: ru ? 'Визит завершён' : 'Visit completed',
        intro: ru
          ? 'Спасибо, что выбрали Qleex! Ваш отзыв поможет другим клиентам.'
          : 'Thanks for choosing Qleex! Your review helps other clients.',
        previewText: ru
          ? 'Спасибо за визит! Поделитесь впечатлениями.'
          : 'Thanks for your visit! Share your experience.',
      },
    },
    'booking-no-show': {
      vars: {
        ...base,
        serviceName: service,
        counterpartyLabel: ru ? 'Клиент' : 'Client',
        counterpartyDisplayName: client,
        startsAt: date,
        ctaUrl: 'https://qleex.com/master/bookings/b_3f8a',
        ctaLabel: ru ? 'Открыть запись' : 'View booking',
        heading: ru ? 'Клиент не пришёл' : 'Client no-show',
        intro: ru
          ? 'Запись зафиксирована как неявка. Если это ошибка — оспорить можно в течение 24 часов.'
          : 'Booking recorded as no-show. You can dispute it within 24 hours.',
        previewText: ru
          ? 'Запись отмечена как неявка.'
          : 'Booking marked as no-show.',
      },
    },
    'booking-reassigned': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: ru ? 'Мария И. (вместо Анны С.)' : 'Maria I. (instead of Anna S.)',
        startsAtDisplay: date,
        transitionLine: ru ? 'Время визита остаётся прежним.' : 'The visit time stays the same.',
        ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
        ctaLabel: ru ? 'Открыть бронь' : 'View booking',
        heading: ru ? 'Сменили мастера' : 'Stylist swap',
        intro: ru
          ? 'Анна не сможет принять вас, но её коллега Мария готова провести услугу в то же время.'
          : 'Anna cannot see you, but her colleague Maria can provide the service at the same time.',
        previewText: ru
          ? 'Салон сменил вам мастера — время осталось прежним.'
          : 'The salon swapped your stylist — time stays the same.',
      },
    },
    'booking-rescheduled': {
      vars: {
        ...base,
        serviceName: service,
        oldStartsAt: ru ? '23 мая 2026, 14:30' : 'May 23, 2026, 2:30 PM',
        newStartsAt: ru ? '24 мая 2026, 11:00' : 'May 24, 2026, 11:00 AM',
        ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
        ctaLabel: ru ? 'Открыть бронь' : 'View booking',
        heading: ru ? 'Бронь перенесена' : 'Booking rescheduled',
        intro: ru
          ? 'Мастер предложил другое время. Если не подходит — отмените или предложите свой вариант.'
          : 'The master suggested another time. If it does not work — cancel or suggest your own.',
        previewText: ru ? 'Время вашей записи изменилось.' : 'Your booking time has changed.',
      },
    },
    'reminder-1h': {
      vars: {
        ...base,
        serviceName: service,
        counterpartyLabel: ru ? 'Мастер' : 'Master',
        counterpartyDisplayName: master,
        ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
        ctaLabel: ru ? 'Открыть бронь' : 'View booking',
        heading: ru ? 'Запись через 1 час' : 'Booking in 1 hour',
        intro: ru
          ? 'Не забудьте о визите — у вас есть час, чтобы добраться до места.'
          : 'Do not forget your visit — you have an hour to get there.',
        previewText: ru ? 'До встречи через час!' : 'See you in an hour!',
      },
    },
    'reminder-24h': {
      vars: {
        ...base,
        serviceName: service,
        counterpartyLabel: ru ? 'Мастер' : 'Master',
        counterpartyDisplayName: master,
        startsAt: date,
        ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
        ctaLabel: ru ? 'Открыть бронь' : 'View booking',
        heading: ru ? 'Запись завтра' : 'Booking tomorrow',
        intro: ru
          ? 'Завтра вас ждёт визит. Если планы поменялись — лучше отменить заранее.'
          : 'Your visit is tomorrow. If plans changed — please cancel in advance.',
        previewText: ru ? 'Напоминаем о завтрашней записи.' : 'Reminder about tomorrow.',
      },
    },
    'payment-receipt': {
      vars: {
        ...base,
        amount: ru ? '2 400' : '2,400',
        currencyLabel: '₽',
        paidAt: ru ? 'Оплачено 23 мая 2026, 14:34 MSK' : 'Paid May 23, 2026 2:34 PM MSK',
        serviceName: service,
        masterDisplayName: master,
        maskedPayment: 'Visa · ****4242',
        fiscalReceiptUrl: 'https://ofd.qleex.com/r/9a8b7c6d',
        heading: ru ? 'Чек об оплате' : 'Payment receipt',
        intro: ru
          ? 'Оплата прошла успешно. Фискальный чек ОФД доступен по кнопке ниже.'
          : 'Payment processed. Fiscal receipt available via the button below.',
        previewText: ru ? 'Чек на 2 400 ₽ за визит.' : 'Receipt for 2,400 ₽.',
      },
    },
    'refund-receipt': {
      vars: {
        ...base,
        amount: ru ? '2 400' : '2,400',
        currencyLabel: '₽',
        refundedAt: ru
          ? 'Возврат оформлен 24 мая 2026, 10:12 MSK'
          : 'Refund issued May 24, 2026 10:12 AM MSK',
        serviceName: service,
        masterDisplayName: master,
        maskedPayment: 'Visa · ****4242',
        fiscalReceiptUrl: 'https://ofd.qleex.com/r/9a8b7c6d',
        heading: ru ? 'Возврат оформлен' : 'Refund issued',
        intro: ru
          ? 'Средства вернутся на карту в течение 3-10 рабочих дней.'
          : 'Funds return to the card within 3-10 business days.',
        previewText: ru ? 'Возврат 2 400 ₽ оформлен.' : 'Refund of 2,400 ₽ issued.',
      },
    },
    'tip-receipt': {
      vars: {
        ...base,
        amount: '500',
        currencyLabel: '₽',
        masterDisplayName: master,
        paidAt: date,
        maskedPayment: 'Visa · ****4242',
        fiscalReceiptUrl: 'https://ofd.qleex.com/r/tip_5a4b3c',
        heading: ru ? 'Спасибо за чаевые!' : 'Thanks for the tip!',
        intro: ru
          ? `${master} получила ваши чаевые. Фискальный чек ОФД доступен по кнопке.`
          : `${master} received your tip. Fiscal receipt available via the button.`,
        previewText: ru ? 'Чек на чаевые 500 ₽.' : 'Tip receipt 500 ₽.',
      },
    },
    'recurring-series-created': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: master,
        intervalLabel: ru ? 'Каждые 3 недели' : 'Every 3 weeks',
        dayOfWeekLabel: ru ? 'Пятница' : 'Friday',
        preferredTime: '14:30',
        ctaUrl: 'https://qleex.com/app/recurring/r_2a4f',
        ctaLabel: ru ? 'Открыть серию' : 'View series',
        heading: ru ? 'Регулярная запись настроена' : 'Recurring booking set up',
        intro: ru
          ? `${master} будет принимать вас каждые 3 недели по пятницам в 14:30.`
          : `${master} will see you every 3 weeks on Fridays at 14:30.`,
        previewText: ru ? 'Регулярная запись настроена.' : 'Recurring booking confirmed.',
      },
    },
    'recurring-series-cancelled': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: master,
        reasonText: ru
          ? 'Мастер временно недоступен. Будущие записи серии отменены.'
          : 'The master is temporarily unavailable. Future series bookings cancelled.',
        ctaUrl: 'https://qleex.com/app/recurring',
        ctaLabel: ru ? 'Мои серии' : 'My series',
        heading: ru ? 'Серия отменена' : 'Series cancelled',
        intro: ru
          ? 'Регулярная запись больше не активна. Уже подтверждённые брони останутся в силе.'
          : 'Recurring booking is no longer active. Already-confirmed bookings remain.',
        previewText: ru
          ? 'Регулярная запись больше не активна.'
          : 'Recurring booking is no longer active.',
      },
    },

    // ── Phase 5: lifecycle + marketing ─────────────────────────────────────
    'account-welcome': {
      vars: {
        ...base,
        ctaUrl: 'https://qleex.com/app',
        ctaLabel: ru ? 'Найти мастера' : 'Find a master',
        heading: ru ? 'Добро пожаловать в Qleex' : 'Welcome to Qleex',
        intro: ru
          ? 'Найдите своего мастера и запишитесь в один тап — без звонков и переписок.'
          : 'Find your master and book in one tap — no calls or chats.',
        previewText: ru
          ? 'Добро пожаловать! Найдите мастера в один тап.'
          : 'Welcome! Find a master in one tap.',
      },
    },
    'account-deletion-confirmed': {
      vars: {
        ...base,
        requestedAt: ru ? '15 мая 2026, 10:00 MSK' : 'May 15, 2026 10:00 AM MSK',
        deletedAt: ru ? '22 мая 2026, 10:00 MSK' : 'May 22, 2026 10:00 AM MSK',
        recoveryWindowText: ru
          ? 'Срок восстановления истёк. Все данные удалены безвозвратно. Если вы передумаете — потребуется заново зарегистрироваться.'
          : 'Recovery window expired. All data permanently deleted. To return, please register anew.',
        heading: ru ? 'Аккаунт удалён' : 'Account deleted',
        intro: ru
          ? 'Ваш аккаунт и все связанные с ним данные были безвозвратно удалены согласно вашему запросу.'
          : 'Your account and all associated data have been permanently deleted per your request.',
        previewText: ru
          ? 'Подтверждение удаления аккаунта Qleex.'
          : 'Confirmation of Qleex account deletion.',
      },
    },
    'account-locked': {
      vars: {
        ...base,
        lockedUntil: ru ? '22 мая 2026, 15:30 MSK' : 'May 22, 2026 3:30 PM MSK',
        ctaUrl: 'https://qleex.com/account/recovery?reason=account-locked',
        ctaLabel: ru ? 'Восстановить доступ' : 'Recover access',
        heading: ru ? 'Аккаунт временно заблокирован' : 'Account temporarily locked',
        intro: ru
          ? 'Из-за нескольких неудачных попыток входа доступ к аккаунту приостановлен. Дождитесь окончания блокировки или восстановите доступ — это закроет активные сессии и позволит задать новый пароль.'
          : 'Multiple failed sign-in attempts paused account access. Wait for the lockout to lift or recover access — this closes active sessions and lets you set a new password.',
        previewText: ru
          ? 'Слишком много неудачных попыток входа — аккаунт временно заблокирован.'
          : 'Too many failed sign-in attempts — account temporarily locked.',
      },
    },
    'aftercare-instructions': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: master,
        instructionsHtml: ru
          ? '<p>Не мочите ногти первые 2 часа.</p><p>Избегайте контакта с агрессивными средствами в течение 24 часов.</p><p>При сухости кутикулы используйте масло.</p>'
          : '<p>Keep nails dry for the first 2 hours.</p><p>Avoid contact with harsh chemicals for 24 hours.</p><p>Apply cuticle oil if dry.</p>',
        ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
        ctaLabel: ru ? 'Открыть бронь' : 'View booking',
        heading: ru ? 'Уход после визита' : 'Aftercare',
        intro: ru
          ? `${master} оставила для вас рекомендации по уходу:`
          : `${master} left aftercare recommendations for you:`,
        previewText: ru ? 'Рекомендации по уходу.' : 'Aftercare instructions.',
      },
    },
    'data-export-ready': {
      vars: {
        ...base,
        fileSize: '2.4 MB',
        expiresAt: ru ? '29 мая 2026, 14:30 MSK' : 'May 29, 2026 2:30 PM MSK',
        downloadUrl: 'https://qleex.com/account/data-export/download?t=tok_export',
        ctaLabel: ru ? 'Скачать архив' : 'Download archive',
        heading: ru ? 'Ваш экспорт данных готов' : 'Your data export is ready',
        intro: ru
          ? 'Архив со всеми данными вашего аккаунта готов к скачиванию. Ссылка действует 7 дней.'
          : 'Archive with all your account data is ready. Link valid for 7 days.',
        previewText: ru
          ? 'Архив данных готов. Ссылка действует 7 дней.'
          : 'Data archive ready. Link valid 7 days.',
      },
    },
    'review-created': {
      vars: {
        ...base,
        ratingStars: '★ ★ ★ ★ ★',
        reviewSnippet: ru
          ? 'Анна — волшебница! Маникюр держится уже три недели, форма идеальная.'
          : 'Anna is a magician! Manicure has held for three weeks, perfect shape.',
        clientDisplayName: client,
        ctaUrl: 'https://qleex.com/master/reviews',
        ctaLabel: ru ? 'Открыть отзыв' : 'View review',
        heading: ru ? 'Новый отзыв!' : 'New review!',
        intro: ru
          ? `${client} оставила отзыв о вашей работе. Спасибо ей — и поделитесь с коллегами.`
          : `${client} left a review about your work. Thank her — and share with colleagues.`,
        previewText: ru
          ? 'Клиент оставил вам 5-звёздочный отзыв.'
          : 'A client left you a 5-star review.',
      },
    },
    'email-add-verify': {
      vars: {
        ...base,
        code: '415829',
        ttlText: ru ? 'Код действителен в течение 10 минут' : 'Code valid for 10 minutes',
        didNotRequest: ru
          ? 'Если вы не запрашивали привязку email — просто проигнорируйте это письмо.'
          : "If you didn't request to attach this email — just ignore the message.",
        heading: ru ? 'Подтвердите email' : 'Verify your email',
        intro: ru
          ? 'Введите код ниже, чтобы привязать этот email к вашему аккаунту Qleex.'
          : 'Enter the code below to attach this email to your Qleex account.',
        previewText: ru
          ? 'Код 415829. Действителен 10 минут.'
          : 'Code 415829. Valid for 10 minutes.',
      },
    },
    'email-changed-confirmed': {
      vars: {
        ...base,
        oldEmail: 'old@example.com',
        newEmail: 'new@example.com',
        changedAt: date,
        heading: ru ? 'Email обновлён' : 'Email updated',
        intro: ru
          ? 'Email на вашем аккаунте Qleex успешно обновлён. Используйте новый адрес для входа.'
          : 'Your Qleex account email was successfully updated. Use the new address to sign in.',
        previewText: ru ? 'Email обновлён.' : 'Email updated.',
      },
    },
    'email-reverted': {
      vars: {
        ...base,
        restoredEmail: 'original@example.com',
        revertedAt: date,
        heading: ru ? 'Смена email отменена' : 'Email change reverted',
        intro: ru
          ? 'Смена email отменена. На аккаунте остался прежний адрес.'
          : 'Email change reverted. The original address remains on the account.',
        previewText: ru
          ? 'Email на аккаунте Qleex не менялся.'
          : 'The email on your Qleex account is unchanged.',
      },
    },
    'gift-card-activated': {
      vars: {
        ...base,
        code: 'GIFT-A4F8-2K9P',
        amountDisplay: '5 000 ₽',
        serviceContextLine: ru ? 'Любая услуга в Qleex' : 'Any service on Qleex',
        expiresAt: ru ? '22 ноября 2026' : 'November 22, 2026',
        purchaserName: ru ? 'Мария К.' : 'Maria K.',
        personalMessage: ru
          ? 'С днём рождения, дорогая! Выбирай любую услугу — на твой вкус. 🎁'
          : 'Happy birthday, dear! Pick any service you like. 🎁',
        ctaUrl: 'https://qleex.com/giftcards/redeem/GIFT-A4F8-2K9P',
        ctaLabel: ru ? 'Использовать сертификат' : 'Redeem gift card',
        heading: ru ? 'Вам подарили сертификат' : 'You received a gift card',
        intro: ru
          ? 'Используйте код ниже при оплате любой услуги в Qleex. Срок действия — 6 месяцев.'
          : 'Use the code below to pay for any Qleex service. Valid for 6 months.',
        previewText: ru
          ? 'Подарочный сертификат на 5 000 ₽.'
          : 'Gift card for 5,000 ₽.',
      },
    },
    'waitlist-slot-available': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: master,
        desiredDate: date,
        ctaUrl: 'https://qleex.com/app/waitlist/claim?t=tok_waitlist',
        ctaLabel: ru ? 'Забронировать слот' : 'Claim the slot',
        heading: ru ? 'Слот освободился' : 'A slot just opened',
        intro: ru
          ? `На дату ${date} освободился слот у ${master}. Слоты разбирают быстро — действуйте.`
          : `A slot opened on ${date} with ${master}. Slots go fast — act now.`,
        previewText: ru ? 'Слот из списка ожидания свободен.' : 'Waitlist slot is open.',
      },
    },
    'abandoned-booking-recovery': {
      vars: {
        ...base,
        serviceName: service,
        masterDisplayName: master,
        desiredStartDisplay: date,
        ctaUrl: 'https://qleex.com/app/booking/continue?t=tok_continue',
        ctaLabel: ru ? 'Завершить бронь' : 'Finish booking',
        heading: ru ? 'Слот ещё свободен' : 'The slot is still open',
        intro: ru
          ? 'Вы начали запись, но не закончили. Слот пока доступен — завершите бронирование, чтобы зафиксировать его.'
          : 'You started a booking but did not finish. The slot is still available — finish to lock it in.',
        previewText: ru
          ? 'Завершите бронь — слот ещё свободен.'
          : 'Finish your booking — slot still open.',
      },
    },
    'daily-summary': {
      vars: {
        ...base,
        bookingCountText: ru ? '3 записи на сегодня' : '3 bookings today',
        firstBookingHint: ru ? 'Первая через 1 час 12 минут.' : 'First in 1 hour 12 minutes.',
        ctaUrl: 'https://qleex.com/master/today',
        ctaLabel: ru ? 'Открыть расписание' : 'Open schedule',
        heading: ru ? 'Ваш день в Qleex' : 'Your day on Qleex',
        intro: ru
          ? 'Сегодня вас ждут три клиента. Удачного дня!'
          : 'Three clients are waiting for you today. Have a great day!',
        previewText: ru ? '3 записи сегодня.' : '3 bookings today.',
      },
      iter: {
        bookings: ru
          ? [
              {
                time: '10:00',
                bookingNumber: '#3892',
                serviceName: 'Маникюр + гель-лак',
                clientLine: 'Екатерина М. · ☎️ 8 (912) 345-67-89',
              },
              {
                time: '13:30',
                bookingNumber: '#3893',
                serviceName: 'Окрашивание',
                clientLine: 'Ольга Р. · ☎️ 8 (912) 555-12-34',
              },
              {
                time: '16:00',
                bookingNumber: '#3894',
                serviceName: 'Педикюр',
                clientLine: 'Анна С. · ☎️ 8 (912) 777-88-99',
              },
            ]
          : [
              {
                time: '10:00 AM',
                bookingNumber: '#3892',
                serviceName: 'Manicure + gel polish',
                clientLine: 'Ekaterina M. · ☎️ +7 912 345 67 89',
              },
              {
                time: '1:30 PM',
                bookingNumber: '#3893',
                serviceName: 'Hair color',
                clientLine: 'Olga R. · ☎️ +7 912 555 12 34',
              },
              {
                time: '4:00 PM',
                bookingNumber: '#3894',
                serviceName: 'Pedicure',
                clientLine: 'Anna S. · ☎️ +7 912 777 88 99',
              },
            ],
      },
    },
    'campaign-body': {
      vars: {
        ...base,
        bodyHtml: ru
          ? `<h2 style="font-family:'Lora',Georgia,serif;font-size:24px;line-height:30px;margin:0 0 16px 0;color:#1A1625;">Летняя коллекция уже здесь</h2>` +
            `<p>Мы добавили 12 новых процедур на лето: от шугаринга до восковой эпиляции. Все мастера сертифицированы.</p>` +
            `<ul><li>Шугаринг — от 800 ₽</li><li>Восковая эпиляция — от 600 ₽</li><li>Спа-педикюр — от 1 500 ₽</li></ul>` +
            `<p><a href="https://qleex.com/summer" style="color:#7C3AED;font-weight:600;">Посмотреть все процедуры →</a></p>`
          : `<h2 style="font-family:'Lora',Georgia,serif;font-size:24px;line-height:30px;margin:0 0 16px 0;color:#1A1625;">Summer collection is here</h2>` +
            `<p>We added 12 new summer services: from sugaring to waxing. All masters are certified.</p>` +
            `<ul><li>Sugaring — from 800 ₽</li><li>Waxing — from 600 ₽</li><li>Spa pedicure — from 1,500 ₽</li></ul>` +
            `<p><a href="https://qleex.com/summer" style="color:#7C3AED;font-weight:600;">View all services →</a></p>`,
        previewText: ru ? 'Новости от Qleex.' : 'News from Qleex.',
      },
    },
  };
}

// ─── render pipeline ────────────────────────────────────────────────────────

/**
 * Process th:each iteration blocks. Finds `<tag ... th:each="b, bStat : ${listKey}" ...>`
 * and repeats the tag for each item in iter[listKey], substituting [(${b.field})] with
 * item.field and conditional th:style based on bStat.last (only `bStat.last` form supported).
 */
function expandEach(html, iter) {
  if (!iter) return html;

  // Match a tag with th:each — captures everything up to the matching closing tag.
  // Limited to single-tag containers (e.g. <div ...>...</div>). Daily-summary uses
  // a top-level <div th:each=...> wrapping the row content, which fits.
  const eachRe =
    /<(\w+)([^>]*?)\sth:each="(\w+)(?:\s*,\s*(\w+))?\s*:\s*\$\{(\w+)\}"([^>]*?)>([\s\S]*?)<\/\1>/g;

  return html.replace(eachRe, (_match, tag, preAttrs, item, status, listKey, postAttrs, body) => {
    const list = iter[listKey];
    if (!Array.isArray(list)) return ''; // no data → drop the block

    // Pre-evaluate any th:style="${bStat.last} ? 'A' : 'B'" inside attrs (only that form).
    const styleConditional = (postAttrs + preAttrs).match(
      /th:style="\$\{(\w+)\.last\}\s*\?\s*'([^']*)'\s*:\s*'([^']*)'"/,
    );

    // Strip the th:each + the conditional th:style from the attrs (we'll re-emit per row).
    const cleanedAttrs =
      ` ${preAttrs} ${postAttrs} `
        .replace(/\sth:each="[^"]*"/, ' ')
        .replace(/\sth:style="[^"]*"/, ' ')
        .trim();

    let out = '';
    for (let i = 0; i < list.length; i++) {
      const row = list[i];
      const isLast = i === list.length - 1;
      const styleAttr = styleConditional
        ? ` style="${isLast ? styleConditional[2] : styleConditional[3]}"`
        : '';

      let rendered = body;
      // Substitute [(${item.field})] markers (Raw bridge form).
      rendered = rendered.replace(new RegExp(`\\[\\(\\$\\{${item}\\.(\\w+)\\}\\)\\]`, 'g'), (_m, f) =>
        row[f] !== undefined ? String(row[f]) : `??${item}.${f}??`,
      );
      // Substitute [[${item.field}]] form too (bridge alt).
      rendered = rendered.replace(new RegExp(`\\[\\[\\$\\{${item}\\.(\\w+)\\}\\]\\]`, 'g'), (_m, f) =>
        row[f] !== undefined ? String(row[f]) : `??${item}.${f}??`,
      );

      out += `<${tag} ${cleanedAttrs}${styleAttr}>${rendered}</${tag}>`;
    }
    return out;
  });
}

function substituteMarkers(html, vars, i18n) {
  return (
    html
      // [[${var}]] — bridge Var
      .replace(/\[\[\$\{([\w.]+)\}\]\]/g, (_, k) =>
        Object.hasOwn(vars, k) ? vars[k] : `??${k}??`,
      )
      // [[#{key}]] — bridge I18n
      .replace(/\[\[#\{([\w.]+)\}\]\]/g, (_, k) =>
        Object.hasOwn(i18n, k) ? i18n[k] : `??${k}??`,
      )
      // [(${var})] — bridge Raw (no escaping; substituted same as Var for preview)
      .replace(/\[\(\$\{([\w.]+)\}\)\]/g, (_, k) =>
        Object.hasOwn(vars, k) ? vars[k] : `??${k}??`,
      )
  );
}

function stripThymeleafAttrs(html) {
  return html
    .replace(/\s+th:if="[^"]*"/g, '')
    .replace(/\s+th:(href|src)="[^"]*"/g, '')
    .replace(/\s+th:text="[^"]*"/g, '')
    .replace(/<th:block[^>]*>/g, '')
    .replace(/<\/th:block>/g, '');
}

function renderOne(name, lang, sample, i18n) {
  const templatePath = resolve(templatesDir, `${name}.html`);
  let html;
  try {
    html = readFileSync(templatePath, 'utf8');
  } catch (e) {
    process.stderr.write(`! missing ${templatePath}: ${e.message}\n`);
    return null;
  }

  html = expandEach(html, sample.iter);
  html = substituteMarkers(html, sample.vars, i18n);
  html = stripThymeleafAttrs(html);

  const langSuffix = lang === 'ru' ? '' : `__${lang}`;
  const outPath = resolve(outDir, `${name}__v2k-preview${langSuffix}.html`);
  writeFileSync(outPath, html, 'utf8');
  return outPath;
}

// ─── CLI ────────────────────────────────────────────────────────────────────

function parseArgs(argv) {
  const args = { lang: 'ru', renderAll: false, all: false, template: null };
  for (const a of argv) {
    if (a === '--all') args.all = true;
    else if (a.startsWith('--lang=')) args.lang = a.split('=')[1];
    else if (!a.startsWith('--')) args.template = a;
  }
  return args;
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  const langs = args.all ? ['ru', 'en'] : [args.lang];

  let rendered = 0;
  for (const lang of langs) {
    const i18n = loadI18n(lang);
    const templates = buildTemplates(lang);

    const names = args.template ? [args.template] : Object.keys(templates);
    for (const name of names) {
      const sample = templates[name];
      if (!sample) {
        process.stderr.write(`! no sample data for "${name}"\n`);
        continue;
      }
      const out = renderOne(name, lang, sample, i18n);
      if (out) {
        process.stdout.write(`wrote ${basename(out)}\n`);
        rendered++;
      }
    }
  }
  process.stdout.write(`\n${rendered} preview(s) rendered.\n`);
}

main();
