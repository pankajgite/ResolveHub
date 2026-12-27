export default function Artwork() {
  return <svg className="art" aria-hidden="true" viewBox="0 0 480 375" fill="none">
    <defs>
      <pattern id="dots" width="18" height="18" patternUnits="userSpaceOnUse">
        <circle cx="9" cy="9" r="1" fill="#75f5da" opacity=".25"/>
      </pattern>
      <linearGradient id="glass" x2="0.9" y2="1">
        <stop stopColor="#56f7d7"/><stop offset="1" stopColor="#078582"/>
      </linearGradient>
      <linearGradient id="edge">
        <stop stopColor="#178987"/><stop offset=".5" stopColor="#41edcc"/><stop offset="1" stopColor="#0c7978"/>
      </linearGradient>
      <path id="tile" d="M115 183 Q99 174 115 165 L223 106 Q240 97 257 106 L365 165 Q381 174 365 183 L257 242 Q240 251 223 242Z"/>
      <g id="chip">
        <path d="M107 174v12q0 5 8 10l108 59q17 9 34 0l108-59q8-5 8-10v-12" fill="url(#edge)"/>
        <use href="#tile" fill="#0a424d" stroke="#41dfcb" strokeWidth="1.4"/>
      </g>
    </defs>
    <rect width="480" height="375" fill="url(#dots)"/>
    <g stroke="#35c6b6" opacity=".55" strokeWidth="1.3">
      <path d="M-10 139l108 58 141 76 160-87h48l45-26M-8 305l117-63h45M345 241l88 48h60M20 99l80 43h54M317 147h57l86-47"/>
      <ellipse cx="240" cy="216" rx="222" ry="112" strokeDasharray="4 7"/>
    </g>
    <g fill="#84ffe1">{[[99,142],[432,289],[400,186],[58,269],[375,147],[240,328]].map(([x,y]) =>
      <circle key={x} cx={x} cy={y} r="3.5" stroke="#26ccbc" strokeOpacity=".25" strokeWidth="8"/>)}</g>
    <use href="#chip" y="68" opacity=".55"/>
    <use href="#chip" y="33" opacity=".85"/>
    <use href="#chip"/>
    <use href="#tile" fill="url(#glass)" stroke="#b7fff1" strokeWidth="2"/>
    <g transform="matrix(1 .54 -1 .54 240 169)">
      <path d="M-40-52H40Q61-52 61-31V22Q61 43 40 43H2L-30 67V43H-40Q-61 43-61 22V-31Q-61-52-40-52" fill="#effffa"/>
      <path d="M-25-3l17 17 32-36" stroke="#097e78" strokeWidth="12" strokeLinecap="round" strokeLinejoin="round"/>
    </g>
  </svg>
}
