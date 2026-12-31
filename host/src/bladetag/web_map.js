// The library polls frequently. Keep route geometry and the current viewport
// across polls, job status changes and switches between Library and Map.
function createActivityMap() {
  const labels = {cycling:'Cycling', walking:'Walking', skating:'Skating', unknown:'Unlabeled'};
  const colors = {cycling:'#56e3dc', walking:'#ffc368', skating:'#fc87ad', unknown:'#bba5ff'};
  const dates = new Intl.DateTimeFormat(undefined, {
    day:'numeric', month:'short', year:'numeric', hour:'2-digit', minute:'2-digit'
  });
  const title = r => Number.isFinite(Date.parse(r.start)) ? dates.format(new Date(r.start)) : r.name;
  const map = L.map('route-map', {
    zoomControl:false, preferCanvas:true, zoomSnap:0.25, maxZoom:19, minZoom:1
  });
  L.control.zoom({position:'bottomright'}).addTo(map);
  L.control.scale({imperial:false}).addTo(map);
  const streets = L.tileLayer(
    'https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}',
    {attribution:'Tiles © Esri, HERE, Garmin, USGS, © OpenStreetMap contributors', maxZoom:19}
  );
  $('#streets').onchange = e => e.target.checked ? streets.addTo(map) : streets.remove();
  streets.on('tileerror', () => {
    if (map.hasLayer(streets)) $('#note').textContent = 'Some street tiles could not load. GPS routes are still available.';
  });
  new ResizeObserver(() => {
    if (!$('#activity-map').hidden) map.invalidateSize();
  }).observe($('#panel'));

  const group = L.featureGroup().addTo(map);
  const routes = new Map();
  let records = [], layers = [], active = null, activity = null, loading = false;

  // At low zoom even a long recording may cover just a few pixels.
  function showMarkers() {
    for (const {path, dot} of layers) {
      const b = path.getBounds();
      const size = map.latLngToLayerPoint(b.getSouthWest()).distanceTo(map.latLngToLayerPoint(b.getNorthEast()));
      if (size < 14) dot.addTo(group);
      else group.removeLayer(dot);
    }
  }
  map.on('zoomend', showMarkers);

  function emphasize(record) {
    for (const {r, path, dot} of layers) {
      const on = r === record;
      const opacity = on ? 1 : record ? 0.22 : 0.8;
      path.setStyle({weight:on ? 5 : 3, opacity, color:on ? '#ffffff' : colors[r.activity]});
      dot.setStyle({fillOpacity:opacity, opacity});
      if (on) path.bringToFront();
    }
  }

  function focusRoute(record, scroll = false) {
    active = record;
    for (const {r, row} of layers) {
      row.setAttribute('aria-pressed', r === record);
      if (scroll && r === record) row.scrollIntoView({block:'nearest'});
    }
    emphasize(record);
    const bounds = record ? layers.find(l => l.r === record).path.getBounds() : group.getBounds();
    if (bounds.isValid()) {
      map.fitBounds(bounds, {paddingTopLeft:[36,74], paddingBottomRight:[40,96], maxZoom:17, animate:false});
    } else {
      map.setView([20,0], 2);
    }
    showMarkers();
    $('#fit').textContent = record ? '← All visible routes' : 'Fit routes';
    $('#fit').disabled = !layers.length;
    let note = 'Select a route or a recording to zoom in.';
    if (!layers.length) note = 'No usable GPS routes in this selection.';
    if (!records.length) note = 'Import a recording to see its route here.';
    if (record) note = labels[record.activity] + ' · ' + title(record);
    $('#note').textContent = note;
  }
  $('#fit').onclick = () => focusRoute(null);

  function makeRow(r) {
    const row = el('button'), line = el('div');
    row.style.setProperty('--color', colors[r.activity]);
    row.title = r.name;
    line.className = 'line';
    const s = r.seconds;
    let duration = '';
    if (s) duration = s < 60 ? s+'s' : (s >= 3600 ? Math.floor(s/3600)+'h ' : '') + Math.floor(s%3600/60)+'m';
    line.append(el('i'), el('span', title(r)), el('span', duration));
    const status = r.failed ? 'GPS unavailable' : r.parts.length ? '' : 'No usable GPS';
    row.append(line, el('small', [labels[r.activity], r.gear, status].filter(Boolean).join(' · ')));
    row.disabled = !r.parts.length;
    row.onclick = () => focusRoute(r);
    row.onmouseenter = () => { if (!row.disabled) emphasize(r); };
    row.onmouseleave = () => emphasize(active);
    return row;
  }

  function render(selectedId) {
    group.clearLayers();
    layers = [];
    const visible = records.filter(r => !activity || r.activity === activity);
    for (const b of document.querySelectorAll('#filters button')) {
      b.setAttribute('aria-pressed', b.value === activity);
    }
    const list = $('#list');
    list.replaceChildren();
    // Keep trips on opposite sides of the date line in the same world copy.
    const anchor = visible.find(r => r.parts.length)?.parts[0][0][1] ?? 0;
    const wrap = x => x - 360 * Math.round((x-anchor)/360);
    for (const r of visible) {
      const row = makeRow(r);
      list.append(row);
      if (!r.parts.length) continue;
      const color = colors[r.activity];
      const coords = r.parts.map(p => p.map(([y,x]) => [y,wrap(x)]));
      const path = L.polyline(coords, {color, weight:3, smoothFactor:0.6}).addTo(group);
      const dot = L.circleMarker(path.getBounds().getCenter(), {radius:5, color:'#162c32', weight:1, fillColor:color});
      for (const layer of [path, dot]) {
        layer.bindTooltip(el('span', labels[r.activity]+' · '+title(r)), {sticky:true});
        layer.on('click', () => focusRoute(r, true));
      }
      layers.push({r, path, dot, row});
    }
    list.scrollTop = 0;
    $('#count').textContent = layers.length+' mapped · '+(visible.length-layers.length)+' without usable GPS';
    focusRoute(layers.find(l => l.r.id === selectedId)?.r ?? null, true);
  }

  function filters() {
    const nav = $('#filters');
    nav.replaceChildren();
    for (const kind of ['', ...Object.keys(labels)]) {
      const n = records.filter(r => !kind || kind === r.activity).length;
      if (kind && !n) continue;
      const b = el('button');
      b.value = kind;
      if (kind) {
        b.style.setProperty('--color', colors[kind]);
        b.append(el('i'));
      }
      b.append(el('span', kind ? labels[kind] : 'All activities'), el('b', n));
      b.onclick = () => { activity = kind; render(); };
      nav.append(b);
    }
  }

  return async function update(datasets) {
    if (loading) return;
    map.invalidateSize();
    const added = datasets.filter(d => !routes.has(d.id));
    if (!added.length && activity !== null && records.length === datasets.length) return;
    loading = true;
    try {
      await Promise.all(added.map(async d => {
        try {
          routes.set(d.id, await api('/api/route/' + encodeURIComponent(d.id)));
        } catch {
          // One unreadable recording must not hide the rest of the library.
          routes.set(d.id, {parts:[], failed:true});
        }
      }));
      // The user may have switched tabs during the initial fetch. Leaflet
      // needs a visible container to calculate the zoom for the routes.
      if ($('#activity-map').hidden) return;
      records = datasets.map(d => ({...d, ...routes.get(d.id)})).sort((a,b) => b.start.localeCompare(a.start));
      activity ??= records.some(r => r.activity === 'cycling') ? 'cycling' : '';
      filters();
      render(active?.id);
    } finally {
      loading = false;
    }
  };
}
