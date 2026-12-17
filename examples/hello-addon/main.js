// Add-ons define a global `addon` with commands and a run(id) that returns text.
// Available host API (needs the matching permission in manifest.json):
//   host.log(msg)          always
//   host.servers()         "servers"   -> JSON [{id,name,type}] (no credentials)
//   host.resources()       "resources" -> JSON [{id,kind,name,node,status,cpu,mem,maxMem}]
//   host.httpGet(url)      "network"   -> https only, hosts listed in manifest "hosts"
var addon = {
  commands: [{ id: "summary", title: "Running guests" }],
  run: function (id) {
    if (id === "summary") {
      var res = JSON.parse(host.resources());
      var guests = res.filter(function (r) { return r.kind === "qemu" || r.kind === "lxc"; });
      var up = guests.filter(function (r) { return r.status === "running"; });
      host.log("summary run");
      return up.length + " of " + guests.length + " guests running";
    }
    return "unknown command";
  }
};
