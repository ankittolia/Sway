# Cloud collection lookup

GET /v1/catalog/lookup?id=gid%3A%2F%2Fshopify%2Fp%2Fexample requires an account bearer token and enabled collection and public catalog flags. Up to 20 identifiers per request (not a collection limit). Uses Shopify lookup_catalog and the existing clothing normalization and rate limits. No metadata persistence. Clients must match product and merchant identities exactly and must not silently replace missing products. Existing composite identifiers require parsing and validation; approved try-on suffixes are not provider IDs. Provider response status and partial results need live validation before enablement.

Reference: https://shopify.dev/docs/agents/catalog/global-catalog
