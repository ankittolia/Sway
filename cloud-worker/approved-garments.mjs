// Operator-curated permissions for exact retailer variant images.
// No client-provided URL is ever fetched; default is an empty allowlist.
export function approvedGarments(env) {
  const provider = env.SWAY_PROVIDER || 'huggingface';
  const eligibleProvider = provider === 'huggingface' || (provider === 'hf-dedicated'
    && env.SWAY_BETA_ENABLED === 'true' && env.SWAY_BETA_CATALOG_TRY_ON_ENABLED === 'true');
  if (env.SWAY_CATALOG_ENABLED !== 'true' || env.SWAY_SAMPLE_ONLY !== 'true' || !eligibleProvider
      || !env.HF_TOKEN || typeof env.SWAY_APPROVED_GARMENTS !== 'string'
      || env.SWAY_APPROVED_GARMENTS.length > 32000) return [];
  try {
    const raw = JSON.parse(env.SWAY_APPROVED_GARMENTS);
    if (!Array.isArray(raw) || raw.length > 50) return [];
    const seen = new Set(), entries = [];
    for (const entry of raw) {
      const {id, product_id, variant_id, seller_domain, image_url, category, photo_type, permission_ref, expires_at} = entry;
      if (typeof id !== 'string' || !/^[a-zA-Z0-9_-]{1,80}$/.test(id) || seen.has(id)
          || ![product_id, variant_id, seller_domain, image_url, permission_ref].every(x => typeof x === 'string' && x.length > 0 && x.length <= 4096)
          || !/^[a-z0-9.-]+\.[a-z]{2,63}$/.test(seller_domain)
          || !['tops','bottoms','one-pieces'].includes(category) || !['flat-lay','model'].includes(photo_type)
          || !Number.isFinite(Date.parse(expires_at)) || Date.parse(expires_at) <= Date.now()) continue;
      const url = new URL(image_url);
      if (url.origin !== 'https://cdn.shopify.com' || url.username || url.password || url.hash || !url.pathname.startsWith('/s/files/')) continue;
      seen.add(id);
      entries.push({id, product_id, variant_id, seller_domain, image_url, category, photo_type});
    }
    return entries;
  } catch { return []; }
}
export function approvedOffer(entries, product, offer) {
  return entries.find(e => e.product_id === product.id && e.variant_id === offer.id
    && e.seller_domain === offer.seller.domain && e.image_url === (offer.image_url || product.image_url));
}
