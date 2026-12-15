# GSTR prep honesty (Phase 7)

SugamFlow `gst-service` builds **incomplete prep** packs from tax snapshots.

| Claim | Reality |
|-------|---------|
| Filing-ready GSTR-1 / 3B | **No** — `filingReady` is always `false` |
| Portal / GSTN auto-submit | **No** — upload only hits a configured GSP adapter; never invents ARN |
| RCM | **Unused** — `reverseCharge` flags emit warnings; packs **omit** `rchrg` (do not treat as `rchrg=N`) |
| ITC | Books estimate from `PURCHASE_INVOICE` / `POST /documents/purchase` only — not 2A/2B matched |
| Multi-GSTIN | Pass `gstRegistrationId` when the tenant has more than one active registration |

Inward path for stock/GRN/AP callers: `POST /api/v1/gst/documents/purchase` (or `documentType=PURCHASE_INVOICE` on `/documents/post`). Supplier GSTIN is stored as counterparty `buyerGstin`.
