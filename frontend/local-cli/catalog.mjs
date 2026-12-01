// Only this allowlist crosses the host/browser boundary. Native model records stay private.
export function validModelId(value) {
  return typeof value === 'string' && value.length > 0 && value.length <= 128 && !/[\s\x00-\x1f\x7f]/u.test(value);
}

export function sanitizeModels(rows) {
  if (!Array.isArray(rows)) return [];
  const seen = new Set();
  return rows.flatMap(row => {
    if (!row || typeof row !== 'object') return [];
    const id = row.id ?? row.modelId;
    if (!validModelId(id) || seen.has(id)) return [];
    seen.add(id);
    const model = { id, name: typeof row.name === 'string' && row.name.length > 0 && row.name.length <= 256 ? row.name : id };
    if (typeof row.vendor === 'string' && row.vendor.length <= 128) model.provider = row.vendor;
    for (const key of ['supportsToolCall', 'supportsImages', 'supportsReasoning']) {
      if (typeof row[key] === 'boolean') model[key] = row[key];
    }
    for (const key of ['maxInputTokens', 'maxOutputTokens']) {
      if (Number.isSafeInteger(row[key]) && row[key] > 0) model[key] = row[key];
    }
    return [model];
  });
}

export function sanitizeCatalog(body) {
  if (!Array.isArray(body?.availableModels)) return sanitizeModels(body?.rawModels ?? body?.models);
  const raw = new Map((Array.isArray(body.rawModels) ? body.rawModels : []).filter(row => row && validModelId(row.id)).map(row => [row.id, row]));
  return sanitizeModels(body.availableModels.map(row => row && ({ ...raw.get(row.modelId ?? row.id), ...row, id: row.modelId ?? row.id })));
}
