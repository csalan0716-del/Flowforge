
const fs = require("fs");

try {
    const input = fs.readFileSync(0, "utf8");
    const data = JSON.parse(input);

    const userCode = data.code;
    const inputData = data.input;

    if (typeof userCode !== "string") {
        throw new Error("Code must be a string.");
    }

    const executeCode = new Function("input", `
    "use strict";
    ${userCode}
`);

    const result = executeCode(inputData);

    console.log(JSON.stringify({
        success: true,
        result: result ?? null
    }));

} catch (error) {
    console.log(JSON.stringify({
        success: false,
        error: error.message
    }));

    process.exitCode = 1;
}
