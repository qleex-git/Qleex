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

  // --- Phase 4: booking lifecycle ---
  'booking-confirmed': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      masterDisplayName: 'Анна Соколова',
      startsAt: '23 мая 2026, 14:30 MSK',
      ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
      ctaLabel: 'Открыть бронь',
      previewText: 'Анна подтвердила вашу запись на 23 мая 14:30.',
    },
    i18n: {
      ...commonI18n,
      'bookingConfirmed.smallCapsLabel': 'Ваша бронь',
      'bookingConfirmed.heading': 'Бронь подтверждена',
      'bookingConfirmed.intro': 'Мастер подтвердил вашу запись. Мы напомним о визите за день и за час до начала.',
      'booking.service': 'Услуга',
      'booking.master': 'Мастер',
      'booking.client': 'Клиент',
      'booking.when': 'Когда',
      'booking.paymentNote.online': 'Оплата онлайн через Qleex. Чек придёт после визита.',
      'booking.paymentNote.onsite': 'Оплата на месте — наличными или картой. Уточните у мастера принимаемые способы.',
    },
  },
  'booking-created': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      clientDisplayName: 'Екатерина М.',
      startsAt: '23 мая 2026, 14:30 MSK',
      ctaUrl: 'https://qleex.com/master/bookings/b_3f8a',
      ctaLabel: 'Подтвердить запись',
      previewText: 'У вас новая запись от клиента на 23 мая 14:30.',
      heading: 'Вам записались',
      intro: 'Клиент только что забронировал слот. Подтвердите запись или предложите другое время.',
    },
    i18n: {
      ...commonI18n,
      'bookingCreated.smallCapsLabel': 'Новая запись',
      'booking.service': 'Услуга',
      'booking.client': 'Клиент',
      'booking.when': 'Когда',
      'booking.paymentNote.onlineMaster': 'Клиент оплатил онлайн. Чек придёт после визита.',
      'booking.paymentNote.onsiteMaster': 'Клиент оплатит на месте — приготовьте кассовый аппарат / терминал.',
    },
  },
  'booking-cancelled': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      startsAt: '23 мая 2026, 14:30 MSK',
      cancelledByText: 'Запись отменена клиентом.',
      ctaUrl: 'https://qleex.com/app/bookings',
      ctaLabel: 'Мои записи',
      previewText: 'Запись отменена.',
      heading: 'Бронь отменена',
      intro: 'Запись больше не активна. Если это сделал не тот, кого вы ожидали — свяжитесь с поддержкой.',
    },
    i18n: {
      ...commonI18n,
      'bookingCancelled.smallCapsLabel': 'Бронь отменена',
      'booking.service': 'Услуга',
      'booking.when': 'Когда',
    },
  },
  'booking-completed': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      masterDisplayName: 'Анна Соколова',
      ctaUrl: 'https://qleex.com/app/bookings/b_3f8a/review',
      ctaLabel: 'Оставить отзыв',
      previewText: 'Спасибо за визит! Поделитесь впечатлениями.',
      heading: 'Визит завершён',
      intro: 'Спасибо, что выбрали Qleex! Ваш отзыв поможет другим клиентам и улучшит мастеру выдачу.',
    },
    i18n: {
      ...commonI18n,
      'bookingCompleted.smallCapsLabel': 'Визит завершён',
      'booking.service': 'Услуга',
      'booking.master': 'Мастер',
      'booking.paymentReceipt.online': 'Оплата прошла. Чек доступен в приложении и продублирован отдельным письмом.',
      'booking.paymentReceipt.onsite': 'Оплачено на месте. Уточняйте чек у мастера, если он не выдавался.',
    },
  },
  'booking-no-show': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      counterpartyLabel: 'Клиент',
      counterpartyDisplayName: 'Екатерина М.',
      startsAt: '23 мая 2026, 14:30 MSK',
      ctaUrl: 'https://qleex.com/master/bookings/b_3f8a',
      ctaLabel: 'Открыть запись',
      previewText: 'Запись отмечена как неявка.',
      heading: 'Клиент не пришёл',
      intro: 'Запись зафиксирована как неявка. Если это ошибка — оспорить можно в течение 24 часов.',
    },
    i18n: {
      ...commonI18n,
      'bookingNoShow.smallCapsLabel': 'Не пришли',
      'booking.service': 'Услуга',
      'booking.when': 'Когда',
    },
  },
  'booking-reassigned': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      masterDisplayName: 'Мария И. (вместо Анны С.)',
      startsAtDisplay: '23 мая 2026, 14:30 MSK',
      transitionLine: 'Время визита остаётся прежним.',
      ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
      ctaLabel: 'Открыть бронь',
      previewText: 'Салон сменил вам мастера — время осталось прежним.',
      heading: 'Сменили мастера',
      intro: 'Анна не сможет принять вас, но её коллега Мария готова провести услугу в то же время. Если так не подходит — отмените бронь.',
    },
    i18n: {
      ...commonI18n,
      'bookingReassigned.smallCapsLabel': 'Смена мастера',
      'booking.service': 'Услуга',
      'booking.master': 'Мастер',
      'booking.when': 'Когда',
    },
  },
  'booking-rescheduled': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      oldStartsAt: '23 мая 2026, 14:30',
      newStartsAt: '24 мая 2026, 11:00',
      ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
      ctaLabel: 'Открыть бронь',
      previewText: 'Время вашей записи изменилось.',
      heading: 'Бронь перенесена',
      intro: 'Мастер предложил другое время. Если не подходит — отмените или предложите свой вариант в чате.',
    },
    i18n: {
      ...commonI18n,
      'bookingRescheduled.smallCapsLabel': 'Бронь перенесена',
      'booking.service': 'Услуга',
      'reschedule.was': 'Было',
      'reschedule.now': 'Стало',
    },
  },
  'reminder-1h': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      counterpartyLabel: 'Мастер',
      counterpartyDisplayName: 'Анна Соколова',
      ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
      ctaLabel: 'Открыть бронь',
      previewText: 'До встречи через час!',
      heading: 'Запись через 1 час',
      intro: 'Не забудьте о визите — у вас есть час, чтобы добраться до места.',
    },
    i18n: {
      ...commonI18n,
      'reminder1h.smallCapsLabel': 'Через час',
      'booking.service': 'Услуга',
    },
  },
  'reminder-24h': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      counterpartyLabel: 'Мастер',
      counterpartyDisplayName: 'Анна Соколова',
      startsAt: '23 мая 2026, 14:30 MSK',
      ctaUrl: 'https://qleex.com/app/bookings/b_3f8a',
      ctaLabel: 'Открыть бронь',
      previewText: 'Напоминаем о завтрашней записи.',
      heading: 'Запись завтра',
      intro: 'Завтра вас ждёт визит. Если планы поменялись — лучше отменить заранее, чтобы мастер успел заполнить слот.',
    },
    i18n: {
      ...commonI18n,
      'reminder24h.smallCapsLabel': 'Завтра',
      'booking.service': 'Услуга',
      'booking.when': 'Когда',
    },
  },
  'payment-receipt': {
    vars: {
      ...commonVars,
      amount: '2 400',
      currencyLabel: '₽',
      paidAt: 'Оплачено 23 мая 2026, 14:34 MSK',
      serviceName: 'Маникюр + покрытие гель-лак',
      masterDisplayName: 'Анна Соколова',
      maskedPayment: 'Visa · ****4242',
      fiscalReceiptUrl: 'https://ofd.qleex.com/r/9a8b7c6d',
      previewText: 'Чек на 2400 ₽ за визит к Анне.',
      heading: 'Чек об оплате',
      intro: 'Оплата прошла успешно. Фискальный чек ОФД доступен по кнопке ниже.',
    },
    i18n: {
      ...commonI18n,
      'paymentReceipt.smallCapsLabel': 'Чек',
      'paymentReceipt.method': 'Способ оплаты',
      'paymentReceipt.fiscalLink': 'Фискальный чек (ОФД)',
      'booking.service': 'Услуга',
      'booking.master': 'Мастер',
    },
  },
  'refund-receipt': {
    vars: {
      ...commonVars,
      amount: '2 400',
      currencyLabel: '₽',
      refundedAt: 'Возврат оформлен 24 мая 2026, 10:12 MSK',
      serviceName: 'Маникюр + покрытие гель-лак',
      masterDisplayName: 'Анна Соколова',
      maskedPayment: 'Visa · ****4242',
      fiscalReceiptUrl: 'https://ofd.qleex.com/r/9a8b7c6d',
      previewText: 'Возврат 2400 ₽ оформлен.',
      heading: 'Возврат оформлен',
      intro: 'Средства вернутся на карту в течение 3-10 рабочих дней. Фискальный чек о возврате — по кнопке ниже.',
    },
    i18n: {
      ...commonI18n,
      'refundReceipt.smallCapsLabel': 'Возврат',
      'refundReceipt.amountLabel': 'Возврат',
      'refundReceipt.fiscalLink': 'Чек о возврате (ОФД)',
      'paymentReceipt.method': 'Способ оплаты',
      'booking.service': 'Услуга',
      'booking.master': 'Мастер',
    },
  },
  'tip-receipt': {
    vars: {
      ...commonVars,
      amount: '500',
      currencyLabel: '₽',
      masterDisplayName: 'Анна Соколова',
      paidAt: '23 мая 2026, 14:55 MSK',
      maskedPayment: 'Visa · ****4242',
      fiscalReceiptUrl: 'https://ofd.qleex.com/r/tip_5a4b3c',
      previewText: 'Чек на чаевые 500 ₽.',
      heading: 'Спасибо за чаевые!',
      intro: 'Анна получила ваши чаевые. Фискальный чек ОФД доступен по кнопке.',
    },
    i18n: {
      ...commonI18n,
      'tipReceipt.smallCapsLabel': 'Чаевые',
      'tipReceipt.toMaster': 'Мастеру',
      'paymentReceipt.fiscalLink': 'Фискальный чек (ОФД)',
    },
  },
  'recurring-series-created': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      masterDisplayName: 'Анна Соколова',
      intervalLabel: 'Каждые 3 недели',
      dayOfWeekLabel: 'Пятница',
      preferredTime: '14:30',
      ctaUrl: 'https://qleex.com/app/recurring/r_2a4f',
      ctaLabel: 'Открыть серию',
      previewText: 'Регулярная запись настроена.',
      heading: 'Регулярная запись настроена',
      intro: 'Анна будет принимать вас каждые 3 недели по пятницам в 14:30. Мы подтвердим каждую запись отдельно.',
    },
    i18n: {
      ...commonI18n,
      'recurringSeriesCreated.smallCapsLabel': 'Регулярная запись',
      'booking.service': 'Услуга',
      'booking.master': 'Мастер',
      'recurring.intervalLabel': 'Частота',
      'recurring.dayOfWeekLabel': 'День недели',
      'recurring.timeLabel': 'Время',
      'recurring.cancelHint': 'Серию можно отменить или редактировать в вашем аккаунте. Каждую запись можно переносить по отдельности.',
    },
  },
  'recurring-series-cancelled': {
    vars: {
      ...commonVars,
      serviceName: 'Маникюр + покрытие гель-лак',
      masterDisplayName: 'Анна Соколова',
      reasonText: 'Мастер временно недоступен. Будущие записи серии отменены.',
      ctaUrl: 'https://qleex.com/app/recurring',
      ctaLabel: 'Мои серии',
      previewText: 'Регулярная запись больше не активна.',
      heading: 'Серия отменена',
      intro: 'Регулярная запись больше не активна. Уже подтверждённые брони останутся в силе — вы получите по ним отдельные напоминания.',
    },
    i18n: {
      ...commonI18n,
      'recurringSeriesCancelled.smallCapsLabel': 'Серия отменена',
      'booking.service': 'Услуга',
      'booking.master': 'Мастер',
    },
  },

  // --- Phase 5: lifecycle/marketing (spot-check subset) ---
  'account-locked': {
    vars: {
      ...commonVars,
      lockedUntil: '21 мая 2026, 15:30 MSK',
      ctaUrl: 'https://qleex.com/account/recovery?reason=account-locked',
      ctaLabel: 'Восстановить доступ',
      previewText: 'Слишком много неудачных попыток входа — аккаунт временно заблокирован.',
      heading: 'Аккаунт временно заблокирован',
      intro: 'Из-за нескольких неудачных попыток входа доступ к аккаунту приостановлен. Дождитесь окончания блокировки или восстановите доступ — это закроет активные сессии и позволит задать новый пароль.',
    },
    i18n: {
      ...commonI18n,
      'accountLocked.smallCapsLabel': 'Аккаунт заблокирован',
    },
  },
  'gift-card-activated': {
    vars: {
      ...commonVars,
      code: 'GIFT-A4F8-2K9P',
      amountDisplay: '5 000 ₽',
      serviceContextLine: 'Любая услуга в Qleex',
      expiresAt: '21 ноября 2026',
      purchaserName: 'Мария К.',
      personalMessage: 'С днём рождения, дорогая! Выбирай любую услугу — на твой вкус. 🎁',
      ctaUrl: 'https://qleex.com/giftcards/redeem/GIFT-A4F8-2K9P',
      ctaLabel: 'Использовать сертификат',
      previewText: 'Подарочный сертификат на 5 000 ₽ активирован.',
      heading: 'Вам подарили сертификат',
      intro: 'Используйте код ниже при оплате любой услуги в Qleex. Срок действия — 6 месяцев.',
    },
    i18n: {
      ...commonI18n,
      'giftCardActivated.smallCapsLabel': 'Подарочный сертификат',
      'giftCard.amount': 'Номинал',
      'giftCard.validUntil': 'Действителен до',
      'giftCard.fromLabel': 'От',
      'booking.service': 'Подходит для',
    },
  },
  'daily-summary': {
    vars: {
      ...commonVars,
      bookingCountText: '3 записи на сегодня',
      firstBookingHint: 'Первая через 1 час 12 минут.',
      ctaUrl: 'https://qleex.com/master/today',
      ctaLabel: 'Открыть расписание',
      previewText: '3 записи сегодня. Первая через 1 ч 12 мин.',
      heading: 'Ваш день в Qleex',
      intro: 'Сегодня вас ждут три клиента. Удачного дня!',
    },
    i18n: {
      ...commonI18n,
      'dailySummary.smallCapsLabel': 'Сегодня',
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
