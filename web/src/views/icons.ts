import { Html } from './html.js';

/** Outlined 24-unit icons drawn for this app as single stroked paths. */
const PATHS = {
  home: 'M4 11l8-7 8 7v9h-5v-6H9v6H4z',
  receipt: 'M6 3h12v18l-3-2-3 2-3-2-3 2zM9 8h6M9 12h6',
  chart: 'M4 20V4M4 20h16M8 16v-4M12 16V8M16 16v-6',
  wallet: 'M4 7h14a2 2 0 012 2v8a2 2 0 01-2 2H6a2 2 0 01-2-2zM4 7l11-3v3M16 13h.01',
  more: 'M5 11a1 1 0 100 2 1 1 0 000-2zM12 11a1 1 0 100 2 1 1 0 000-2zM19 11a1 1 0 100 2 1 1 0 000-2z',
  add: 'M12 5v14M5 12h14',
  back: 'M20 12H5M11 6l-6 6 6 6',
  next: 'M9 6l6 6-6 6',
  search: 'M11 4a7 7 0 100 14 7 7 0 000-14zM16 16l4 4',
  filter: 'M4 7h16M7 12h10M10 17h4',
  edit: 'M4 20h4L19 9l-4-4L4 16zM13 7l4 4',
  check: 'M5 12l5 5 9-10',
  close: 'M6 6l12 12M18 6L6 18',
  info: 'M12 3a9 9 0 100 18 9 9 0 000-18zM12 11v5M12 8h.01',
  alert: 'M12 4l9 16H3zM12 10v4M12 17h.01',
  bag: 'M6 8h12l1 12H5zM9 8a3 3 0 016 0',
  gift: 'M4 10h16v4H4zM6 14v6h12v-6M12 10v10M12 10c-6 0-5-6-2-5 1.5.500 2 3 2 5zM12 10c6 0 5-6 2-5-1.5.500-2 3-2 5z',
  undo: 'M8 5L4 9l4 4M4 9h10a5 5 0 010 10H9',
  swap: 'M4 8h15M15 4l4 4-4 4M20 16H5M9 12l-4 4 4 4',
  card: 'M3 6h18v12H3zM3 10h18M7 15h3',
  percent: 'M6 18L18 6M7.5 6a1.5 1.5 0 100 3 1.5 1.5 0 000-3zM16.5 15a1.5 1.5 0 100 3 1.5 1.5 0 000-3z',
  bank: 'M4 10l8-6 8 6zM6 10v7M10 10v7M14 10v7M18 10v7M4 20h16',
  cash: 'M3 7h18v10H3zM12 9.5a2.5 2.5 0 100 5 2.5 2.5 0 000-5z',
  link: 'M10 14a4 4 0 005.7 0l3-3a4 4 0 00-5.7-5.7l-1 1M14 10a4 4 0 00-5.7 0l-3 3a4 4 0 005.7 5.7l1-1',
  file: 'M6 3h8l4 4v14H6zM14 3v4h4',
  history: 'M4 12a8 8 0 108-8 8 8 0 00-7 4M5 4v4h4M12 8v4l3 2',
  archive: 'M4 5h16v4H4zM6 9v11h12V9M10 13h4',
  target: 'M12 3a9 9 0 100 18 9 9 0 000-18zM12 8a4 4 0 100 8 4 4 0 000-8z',
  repeat: 'M5 11a7 7 0 0112-4l2 2M19 5v4h-4M19 13a7 7 0 01-12 4l-2-2M5 19v-4h4',
  tag: 'M4 4h8l8 8-8 8-8-8zM8 8h.01',
  store: 'M4 9l2-5h12l2 5M4 9h16M5 9v11h14V9M10 20v-6h4v6',
  box: 'M4 8l8-4 8 4v8l-8 4-8-4zM4 8l8 4 8-4M12 12v8',
  settings:
    'M12 9a3 3 0 100 6 3 3 0 000-6zM12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M5.6 18.4l2.1-2.1M16.3 7.7l2.1-2.1',
  phone: 'M7 3h10v18H7zM11 18h2',
  trash: 'M5 7h14M9 7V4h6v3M7 7l1 13h8l1-13',
  logout: 'M10 4H5v16h5M14 8l4 4-4 4M18 12H9',
  food: 'M7 3v8M5 3v5a2 2 0 004 0V3M7 11v10M16 3c-2 1-3 4-3 7h3zM16 10v11',
  device: 'M3 5h13v9H3zM7 18h5M18 9h3v10h-3z',
  car: 'M4 16v-4l2-5h12l2 5v4zM4 12h16M7 16v2M17 16v2',
  heart: 'M12 20C5 15 3 12 3 9a4.5 4.5 0 019-1 4.5 4.5 0 019 1c0 3-2 6-9 11z',
  cloud: 'M7 18a4 4 0 010-8 5 5 0 019.8-1A4.5 4.5 0 0117 18z',
  play: 'M4 5h16v14H4zM10 9l5 3-5 3z',
  tools: 'M14 6a4 4 0 005 5l-9 9-4-4 9-9zM19 11l1-1',
  shield: 'M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6z',
  download: 'M12 4v11M7 11l5 5 5-5M5 20h14',
} as const;

export type Icon = keyof typeof PATHS;

export const icon = (name: Icon): Html =>
  new Html(`<svg class="i" viewBox="0 0 24 24" aria-hidden="true"><path d="${PATHS[name]}"/></svg>`);

/** Category icons are stored by the names the phone app uses. */
export const CATEGORY_ICONS: Readonly<Record<string, readonly [Icon, string]>> = {
  shopping_bag: ['bag', 'Shopping bag'],
  devices: ['device', 'Devices'],
  restaurant: ['food', 'Restaurant'],
  shopping_basket: ['store', 'Shop'],
  cookie: ['gift', 'Treats'],
  checkroom: ['tag', 'Clothing'],
  home: ['home', 'Home'],
  cloud: ['cloud', 'Cloud'],
  language: ['link', 'Web'],
  dns: ['box', 'Hosting'],
  apps: ['settings', 'Apps'],
  movie: ['play', 'Video'],
  directions_car: ['car', 'Car'],
  local_gas_station: ['car', 'Fuel'],
  build: ['tools', 'Repairs'],
  verified_user: ['shield', 'Insurance'],
  receipt: ['receipt', 'Bills'],
  favorite: ['heart', 'Health'],
  theaters: ['play', 'Entertainment'],
  payments: ['cash', 'Payments'],
  percent: ['percent', 'Percent'],
};
export const categoryIcon = (name: string | null | undefined): Icon => (name ? CATEGORY_ICONS[name]?.[0] : undefined) ?? 'tag';
