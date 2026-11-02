"use strict";
(function () {
  var toggle = document.querySelector(".nav-toggle");
  var sidebar = document.getElementById("sidebar");
  var search = document.getElementById("menu-filter");
  var empty = document.getElementById("menu-empty");
  var groups = Array.prototype.slice.call(document.querySelectorAll("[data-menu-group]"));
  var initialOpen = groups.map(function (group) { return group.open; });
  function closeNavigation() {
    document.body.classList.remove("nav-open");
    toggle.setAttribute("aria-expanded", "false");
  }
  toggle.addEventListener("click", function () {
    var open = document.body.classList.toggle("nav-open");
    toggle.setAttribute("aria-expanded", String(open));
    if (open) search.focus();
  });
  sidebar.addEventListener("click", function (event) {
    if (event.target.closest("a")) closeNavigation();
  });
  document.addEventListener("keydown", function (event) {
    if (event.key === "Escape") {
      closeNavigation();
      if (sidebar.contains(document.activeElement)) toggle.focus();
    }
  });
  search.addEventListener("input", function () {
    var query = search.value.trim().toLowerCase();
    var visible = 0;
    groups.forEach(function (group, index) {
      var matches = !query || group.textContent.toLowerCase().indexOf(query) >= 0;
      group.hidden = !matches;
      group.open = query ? matches : initialOpen[index];
      if (matches) visible += 1;
    });
    empty.hidden = visible !== 0;
  });
})();
