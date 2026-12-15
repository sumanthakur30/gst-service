-- Phase 7: inward / ITC + multi-GSTIN filter support.
-- PURCHASE_INVOICE is a DocumentType enum value (VARCHAR); no CHECK constraint change needed.
-- Index speeds GSTR period loads filtered by seller_gst_registration_id.

CREATE INDEX IF NOT EXISTS idx_tax_snap_tenant_reg_date
    ON tax_document_snapshot (tenant_id, seller_gst_registration_id, document_date DESC);

COMMENT ON COLUMN tax_document_snapshot.document_type IS
    'TAX_INVOICE|BILL_OF_SUPPLY|CREDIT_NOTE|DEBIT_NOTE|SALES_RECEIPT|PURCHASE_INVOICE. '
    'PURCHASE_INVOICE is inward (books ITC); not an outward GSTR-1 supply.';
