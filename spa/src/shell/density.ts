/** Row density: one row-height + spacing token pair, user-switchable and persisted (skill §6). */
export const DENSITIES = ['comfortable', 'compact', 'condensed'] as const
export type Density = (typeof DENSITIES)[number]
