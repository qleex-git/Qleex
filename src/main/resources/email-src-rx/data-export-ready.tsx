/**
 * DATA_EXPORT_READY email — v2k motif. 152-ФЗ ст.14 export delivered.
 * Download link is signed with 7-day TTL.
 * Composes from primitives in `_local/`. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function DataExportReady(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="dataExportReady.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="dataExportReady.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="dataExportReady.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="dataExport.fileLabel" />} value={<Var k="fileSize" />} />
        <InfoRow label={<I18n k="dataExport.expiresAt" />} value={<Var k="expiresAt" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${downloadUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={240}
        />
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
