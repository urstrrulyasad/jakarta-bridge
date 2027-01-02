const paths = {
  moon: 'M20 14A9 9 0 0 1 10 3a9.1 9.1 0 1 0 10 11Z',
  sun: 'M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5M17 12a5 5 0 1 1-10 0 5 5 0 0 1 10 0Z',
  key: 'M10.5 13.5a5.5 5.5 0 1 1 2 2L9 19H6v3H2v-4l8.5-8.5M17 7h.1',
  arrow: 'M3 12h17M14 5l7 7-7 7',
  file: 'M5 2h9l5 5v15H5ZM14 2v6h5M9 13h6m-6 4h4',
  upload: 'M12 16V3m-5 5 5-5 5 5M4 15v5h16v-5',
  download: 'M12 3v13m-5-5 5 5 5-5M4 16v5h16v-5',
  logout: 'M10 4H4v16h6m-1-8h12m-5-5 5 5-5 5',
  lock: 'M5 11h14v10H5ZM8 11V7a4 4 0 0 1 8 0v4m-4 4v2',
  history: 'M3 4v5h5M4 9a8.5 8.5 0 1 1-.1 6M12 7v5l3 2',
  chevron: 'm9 6 6 6-6 6',
  close: 'M6 6l12 12M6 18 18 6',
  warning: 'M12 3 2 21h20L12 3Zm0 6v5m0 3v.1',
  check: 'm4 13 5 5L20 6',
  refresh: 'M20 4v5h-5m-11 11v-5h5M20 9a8.5 8.5 0 0 0-16 0m0 6a8.5 8.5 0 0 0 16 0'
};

export function Icon({name, size=18}: {name:keyof typeof paths; size?:number}) {
  return <svg aria-hidden="true" viewBox="0 0 24 24" width={size} height={size} fill="none"
    stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
    <path d={paths[name]}/>
  </svg>;
}

export function Mark() {
  return <svg aria-hidden="true" width="38" height="38" viewBox="0 0 38 38">
    <rect width="38" height="38" rx="11" fill="var(--ink)"/>
    <path d="M7 26V14h6v12m12 0V14h6v12M7 19h5a7 7 0 0 0 7-7 7 7 0 0 0 7 7h5"
      stroke="var(--surface)" strokeWidth="2.6" fill="none"/>
    <path d="M8 26h22" stroke="var(--signal)" strokeWidth="3"/>
  </svg>;
}

/** Two isometric packages connected by a suspension bridge. No external assets. */
export function Bridge() {
  return <svg viewBox="0 0 440 206" className="bridge" fill="none" aria-hidden="true">
    <g stroke="currentColor" strokeOpacity=".2" strokeDasharray="4 4">
      {[0,1,2,3,4,5].map(i=><path key={i} d={'M'+(i*55-20)+' 200l330-165M'+(i*55+130)+' 200-330-165'}/>)}
    </g>
    {[0,264].map(x=><g key={x} transform={'translate('+x+' 0)'} stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round">
      {[32,16,0].map(offset=><g key={offset} transform={'translate(0 '+offset+')'}>
        <path d="M19 108l69-34 69 34v12l-69 34-69-34Z" fill="var(--surface)"/>
        <path d="m19 108 69 34v12l-69-34Z" fill="var(--pale)"/>
        <path d="m19 108 69 34 69-34M88 142v12"/>
        <path d="m32 120 8 4" strokeWidth="3"/>
      </g>)}
    </g>)}
    {[0,18].map(y=><g key={y} transform={'translate('+(y? -18:18)+' '+y+')'}
      stroke="currentColor" strokeWidth="2" fill="none" strokeLinejoin="round">
      <path d="M70 104h264m-223 0V28m182 76V28M70 104q27-29 41-76c42 77 140 77 182 0q14 47 41 76" />
      {[0,1,2,3,4,5,6].map(i=><path key={i} d={'M'+(134+i*22.7)+' 104V'+[57,74,83,86,83,74,57][i]}/>)}
    </g>)}
    <path d="M88 104h264l-36 18H52Z" fill="var(--signal)" stroke="currentColor" strokeWidth="2"/>
    <path d="M92 113h215" stroke="currentColor" strokeWidth="1.7" strokeDasharray="10 7"/>
    <path d="m93 46 36-18m146 18 36-18M93 46v76m182-76v76" stroke="currentColor" strokeWidth="3"/>
  </svg>;
}
