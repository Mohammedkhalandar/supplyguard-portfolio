# Design system

The Compliance Command Center uses midnight navy navigation, teal status accents, and cool off-white surfaces. Manrope Variable sets headings and Instrument Sans Variable sets body copy. Both ship locally through Fontsource under the SIL Open Font License.

CSS custom properties in frontend/src/styles.css define type, color, spacing, radii, shadows, and motion. Cards, icon buttons, navigation links, and status badges use the same tokens throughout. The desktop sidebar transforms into wrapped navigation on smaller screens. Metric cards switch from four to two to one column. Light and dark themes start from the device preference and remember explicit selections when storage is available.

The shell includes a skip link, visible keyboard focus, 44px buttons, and live status announcements. Motion is limited to short control transitions and respects the reduced-motion preference. Unavailable supplier metrics use an em dash and a text explanation.
