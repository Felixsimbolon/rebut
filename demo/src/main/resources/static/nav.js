// Keeps ?fixture on the links of the top bar, so a simulated visit stays simulated from page to page.
(function () {
  var search = location.search;
  if (!search) return;
  var links = document.querySelectorAll(".rb-links a");
  for (var i = 0; i < links.length; i++) {
    var href = links[i].getAttribute("href");
    if (!href || href.indexOf("?") !== -1) continue;
    var hash = href.indexOf("#");
    links[i].setAttribute("href", hash === -1 ? href + search : href.slice(0, hash) + search + href.slice(hash));
  }
})();
