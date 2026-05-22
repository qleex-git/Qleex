/**
 * AUDIT_EXPORT_READY — admin-unique. Async audit-log CSV export delivered
 * via email when admin requests a large date range. Parallels user-side
 * `data-export-ready` but for compliance/audit data the admin pulls under
 * `/api/v1/admin/audit/export`.
 *
 * Etalon = otp-login-admin.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutAdminV2 } from './_local/LayoutAdminV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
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

export default function AuditExportReadyAdmin(): ReactNode {
  return (
    <LayoutAdminV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="auditExportReadyAdmin.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="auditExportReadyAdmin.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="auditExport.dateRange" />} value={<Var k="dateRange" />} />
        <InfoRow label={<I18n k="auditExport.rowCount" />} value={<Var k="rowCount" />} />
        <InfoRow label={<I18n k="dataExport.fileLabel" />} value={<Var k="fileSize" />} />
        <InfoRow label={<I18n k="dataExport.expiresAt" />} value={<Var k="expiresAt" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${downloadUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="black"
          width={260}
        />
      </Section>

      <LegalFooter />
    </LayoutAdminV2>
  );
}
