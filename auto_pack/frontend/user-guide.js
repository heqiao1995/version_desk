import { element } from './app-core.js?v=@frontend.asset.version@';

function appendText(node, text) {
  for (const part of text.split(/(`[^`]+`|\*\*[^*]+\*\*)/)) {
    if (part.startsWith('`') && part.endsWith('`')) node.append(element('code', '', part.slice(1, -1)));
    else if (part.startsWith('**') && part.endsWith('**')) node.append(element('strong', '', part.slice(2, -2)));
    else if (part) node.append(part);
  }
}

function renderTable(lines) {
  const table = element('table');
  const addRow = (parent, line, tag) => {
    const row = element('tr');
    for (const value of line.slice(1, -1).split('|')) {
      const cell = element(tag);
      if (tag === 'th') cell.scope = 'col';
      appendText(cell, value.trim());
      row.append(cell);
    }
    parent.append(row);
  };
  addRow(table.createTHead(), lines[0], 'th');
  const body = table.createTBody();
  for (const line of lines.slice(2)) addRow(body, line, 'td');
  const scroll = element('div', 'guide-table-scroll');scroll.append(table);
  return scroll;
}

// The bundled guide uses headings, paragraphs, simple lists and tables. Build DOM from its text.
function renderGuide(markdown) {
  const content = document.createDocumentFragment();
  const contents = element('nav', 'guide-contents');contents.setAttribute('aria-label', '手册目录');
  for (const block of markdown.trim().split(/\n\s*\n/)) {
    const heading = /^(#{1,3})\s+(.+)$/.exec(block);
    if (heading) {
      const level = heading[1].length, title = element(`h${level}`, '', heading[2]);
      if (level === 2) {
        if (!contents.parentNode) content.append(contents);
        title.id = `section-${contents.childElementCount + 1}`;
        const link = element('a', '', heading[2]);link.href = `#${title.id}`;contents.append(link);
      }
      content.append(title);
      continue;
    }
    const lines = block.split('\n').map(line => line.trim());
    if (lines[0].startsWith('|') && /^\|(?:\s*-{3,}\s*\|)+$/.test(lines[1] || '')) {
      content.append(renderTable(lines));
    } else if (/^(?:- |\d+\. )/.test(lines[0])) {
      const list = element(lines[0].startsWith('- ') ? 'ul' : 'ol');
      for (const line of lines) {
        const item = element('li');appendText(item, line.replace(/^(?:- |\d+\. )/, ''));list.append(item);
      }
      content.append(list);
    } else {
      const paragraph = element('p');appendText(paragraph, lines.join(' '));content.append(paragraph);
    }
  }
  return content;
}

async function loadGuide() {
  const article = document.getElementById('guide-content');
  try {
    const response = await fetch('/USER_GUIDE.md?v=@frontend.asset.version@');
    if (!response.ok) throw new Error('Guide unavailable');
    article.replaceChildren(renderGuide((await response.text()).replace(/\r\n/g, '\n')));
    if (location.hash) document.getElementById(location.hash.slice(1))?.scrollIntoView();
  } catch {
    const message = element('p', '', '用户手册加载失败，请刷新页面重试。');message.setAttribute('role', 'alert');article.replaceChildren(message);
  } finally {
    article.removeAttribute('aria-busy');
  }
}

loadGuide();
