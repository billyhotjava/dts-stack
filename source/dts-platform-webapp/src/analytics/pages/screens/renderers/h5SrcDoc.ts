const H5_SRCDOC_ANCHOR_FIX_MARKER = "__dtsSrcdocAnchorFix";

/**
 * In `<iframe srcdoc="..." sandbox="allow-scripts">`, the document URL is `about:srcdoc`,
 * while its fallback base URL inherits the parent page's URL per the HTML standard.
 * Clicking `<a href="#section">` therefore resolves to `<parent-url>#section` and triggers
 * a full cross-document navigation away from the H5 page instead of scrolling in-page.
 *
 * This lightweight runtime shim intercepts unhandled hash-only anchor clicks inside the
 * srcdoc document and scrolls directly to the matching element (by `id` or `name`) or the
 * top of the page, without mutating `document.baseURI`, sandbox flags, or parent history.
 */
const H5_SRCDOC_ANCHOR_FIX_SCRIPT = `<script>(function(){if(window.${H5_SRCDOC_ANCHOR_FIX_MARKER})return;window.${H5_SRCDOC_ANCHOR_FIX_MARKER}=true;document.addEventListener("click",function(e){if(e.defaultPrevented)return;var el=e.target;if(el&&el.nodeType!==1)el=el.parentNode;while(el&&el.nodeType===1){var tag=el.tagName?el.tagName.toUpperCase():"";if((tag==="A"||tag==="AREA")&&(el.hasAttribute("href")||el.hasAttribute("xlink:href")))break;el=el.parentElement||el.parentNode;}if(!el||el.nodeType!==1)return;var raw=(el.getAttribute("href")||el.getAttribute("xlink:href")||"").trim();if(!raw||raw.charAt(0)!=="#")return;var targetAttr=(el.getAttribute("target")||"").trim().toLowerCase();if(targetAttr&&targetAttr!=="_self")return;e.preventDefault();var frag=raw.slice(1);var docEl=document.documentElement;var body=document.body;var smooth=(docEl&&getComputedStyle(docEl).scrollBehavior==="smooth")||(body&&getComputedStyle(body).scrollBehavior==="smooth");var behavior=smooth?"smooth":"auto";function scrollToTop(){try{window.scrollTo({top:0,behavior:behavior});}catch(_){window.scrollTo(0,0);}if(docEl){if(typeof docEl.scrollTo==="function"){try{docEl.scrollTo({top:0,behavior:behavior});}catch(_){docEl.scrollTop=0;}}else{docEl.scrollTop=0;}}if(body){if(typeof body.scrollTo==="function"){try{body.scrollTo({top:0,behavior:behavior});}catch(_){body.scrollTop=0;}}else{body.scrollTop=0;}}}if(!frag){scrollToTop();return;}var decoded=frag;try{decoded=decodeURIComponent(frag);}catch(_){}var target=document.getElementById(decoded)||(decoded!==frag?document.getElementById(frag):null)||document.getElementsByName(decoded)[0]||(decoded!==frag?document.getElementsByName(frag)[0]:null);if(target&&typeof target.scrollIntoView==="function"){try{target.scrollIntoView({behavior:behavior,block:"start",inline:"nearest"});}catch(_){target.scrollIntoView(true);}}else if(frag.toLowerCase()==="top"){scrollToTop();}});})();</script>`;

export function prepareH5SrcDoc(html: string): string {
	if (!html || html.includes(H5_SRCDOC_ANCHOR_FIX_MARKER)) {
		return html;
	}
	const lower = html.toLowerCase();
	const bodyCloseIndex = lower.lastIndexOf("</body>");
	if (bodyCloseIndex >= 0) {
		return `${html.slice(0, bodyCloseIndex)}${H5_SRCDOC_ANCHOR_FIX_SCRIPT}${html.slice(bodyCloseIndex)}`;
	}
	const htmlCloseIndex = lower.lastIndexOf("</html>");
	if (htmlCloseIndex >= 0) {
		return `${html.slice(0, htmlCloseIndex)}${H5_SRCDOC_ANCHOR_FIX_SCRIPT}${html.slice(htmlCloseIndex)}`;
	}
	return `${html}${H5_SRCDOC_ANCHOR_FIX_SCRIPT}`;
}
