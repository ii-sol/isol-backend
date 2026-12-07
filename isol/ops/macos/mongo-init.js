const notifications = db.getSiblingDB("notificationDatabase");
const upgrading = typeof isolMissionMigrationPassword === "string";

if (upgrading) {
  db.getSiblingDB("admin").auth(process.env.MONGO_INITDB_ROOT_USERNAME, process.env.MONGO_INITDB_ROOT_PASSWORD);
} else {
  notifications.createUser({
    user: "isol_api",
    pwd: process.env.MONGO_API_PASSWORD,
    roles: [{ role: "readWrite", db: "notificationDatabase" }],
  });
}

const password = upgrading ? isolMissionMigrationPassword : process.env.MONGO_MISSION_PASSWORD;
if (password) {
  if (!/^[0-9a-f]{48,}$/.test(password)) {
    throw new Error("Invalid mission notification credential.");
  }

  if (!notifications.getCollectionNames().includes("notification")) {
    notifications.createCollection("notification");
  }

  if (!notifications.getRole("isol_mission_outbox")) {
    notifications.createRole({
      role: "isol_mission_outbox",
      privileges: [{
        resource: { db: "notificationDatabase", collection: "notification" },
        actions: ["find", "insert", "update"],
      }],
      roles: [],
    });
  }

  if (!notifications.getUser("isol_mission")) {
    notifications.createUser({
      user: "isol_mission",
      pwd: password,
      roles: [{ role: "isol_mission_outbox", db: "notificationDatabase" }],
    });
  }

  if (upgrading) {
    const verification = new Mongo("mongodb://127.0.0.1:27017").getDB("notificationDatabase");
    verification.auth("isol_mission", password);
    verification.getCollection("notification").findOne({}, { _id: 1 });
  }
}
