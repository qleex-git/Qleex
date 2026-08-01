/**
 * ACCOUNT_WELCOME — вариант для МАСТЕРА (master.qleex.com).
 *
 * Аудит писем 2026-08-01: приветствие отправлялось ТОЛЬКО клиентам —
 * `RegistrationService` слал его при `context == AccountContext.CLIENT`, поэтому
 * зарегистрировавшийся мастер не получал вообще ничего. Это не косметический
 * пробел: первое письмо задаёт следующий шаг, а у мастера он совсем другой, чем
 * у клиента. Клиенту нужен каталог, мастеру — заполнить профиль, добавить услуги
 * и открыть расписание, иначе его просто не найдут в поиске.
 *
 * Поэтому у варианта СВОИ тексты (`accountWelcomeMaster.*`), а не переиспользование
 * клиентских: копия «найдите мастера и забронируйте» мастеру бессмысленна.
 *
 * Оформление — LayoutMasterV2 (тёмная тема с золотым акцентом), как у остальных
 * мастерских писем: получатель сразу видит, что это кабинет мастера, а не клиентский.
 *
 * Модель Thymeleaf:
 *   subject, previewText              — резолвятся из i18n выше по стеку
 *   ctaUrl, ctaLabel                  — переход в кабинет мастера (онбординг)
 *   reasonForReceipt, manageUrl, …    — общий подвал
 */
import type { ReactNode } from 'react';
import { I18n } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Hr, Section, Text } from '@react-email/components';
import { LayoutMasterV2 } from './_local/LayoutMasterV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '24px',
  color: '#6B5F85',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const smallPrintSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const dividerStyle = {
  width: '100%',
  border: 'none',
  borderTop: `1px solid ${colorsV2.hairlineFaint}`,
  margin: '0 0 16px 0',
} as const;

const smallPrintTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

export default function AccountWelcomeMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="accountWelcomeMaster.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="accountWelcomeMaster.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="accountWelcomeMaster.intro" />
        </Text>
      </Section>

      {/*
        Три шага вместо сплошного абзаца: мастеру нужен не рассказ о сервисе, а
        понятный порядок действий. Профиль без услуг и расписания не появляется
        в каталоге — об этом сказано прямо, чтобы человек не ждал записей впустую.
      */}
      <InfoCard>
        <InfoRow
          label={<I18n k="accountWelcomeMaster.step1Label" />}
          value={<I18n k="accountWelcomeMaster.step1Value" />}
        />
        <InfoRow
          label={<I18n k="accountWelcomeMaster.step2Label" />}
          value={<I18n k="accountWelcomeMaster.step2Value" />}
        />
        <InfoRow
          label={<I18n k="accountWelcomeMaster.step3Label" />}
          value={<I18n k="accountWelcomeMaster.step3Value" />}
          last
        />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="black"
          width={260}
        />
      </Section>

      <Section style={smallPrintSectionStyle} className="qleex-card">
        <Hr style={dividerStyle} className="qleex-divider" />
        <Text style={smallPrintTextStyle} className="qleex-mute">
          <I18n k="accountWelcomeMaster.smallPrint" />
        </Text>
      </Section>

      <LegalFooter />
    </LayoutMasterV2>
  );
}
